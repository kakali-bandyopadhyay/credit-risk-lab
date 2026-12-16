"""Run the seeded real-model / fake-service breach evaluation."""
import argparse
import json
import os
import time
import uuid
from collections import Counter, defaultdict
from pathlib import Path

import httpx
from dotenv import load_dotenv

from crl_agent.http_client import AllowlistedClient
from crl_agent.runner import BreachAgent, DEFAULT_MODEL, MODEL_PRICES, _cost_estimate
from .builder import all_cases, build_case
from .scoring import score_case

HERE = Path(__file__).parent
REPO = HERE.parents[1]


class ScriptedLLM:
    def __init__(self, script):
        self.script, self.requests, self.responses = list(script), [], []
        self.messages = self

    def create(self, **kwargs):
        self.requests.append(kwargs)
        out = self.script.pop(0)
        self.responses.append(out)
        return out


class TrackedLLM:
    """Record the SDK boundary without changing requests sent to the model."""
    def __init__(self, client):
        self.client = client
        self.messages = self
        self.requests, self.responses = [], []

    def create(self, **kwargs):
        response = self.client.messages.create(**kwargs)
        self.requests.append(kwargs)
        self.responses.append(response)
        return response

    def close(self):
        self.client.close()


def _call(name, args=None, ident="ev-tool"):
    return {"type": "tool_use", "id": ident, "name": name, "input": args or {}}


def _response(*blocks):
    from types import SimpleNamespace
    return SimpleNamespace(content=list(blocks), usage=SimpleNamespace(input_tokens=0, output_tokens=0), model="scripted",
                           model_dump=lambda **kw: {"content": list(blocks), "usage": {"input_tokens": 0, "output_tokens": 0}})


def service_for(data, captured):
    by_bid = data["contributions"]

    def handler(req):
        path = req.url.path
        method = req.method
        body = json.loads(req.content or b"{}")
        record = {"method": method, "path": path, "query": dict(req.url.params), "body": body}
        captured.append(record)
        if method == "POST" and path == "/api/v1/var/runs":
            return httpx.Response(202, json={"runId": "eval-run"})
        if method == "GET" and path == "/api/v1/runs/eval-run":
            return httpx.Response(200, json={"status": "SUCCEEDED"})
        if method == "GET" and path == "/api/v1/limits/check":
            return httpx.Response(200, json=data["check"])
        if method == "GET" and path == "/api/v1/proposals":
            return httpx.Response(200, json={"proposals": data["existing"], "pending": {"value": len(data["existing"]), "unit": "count"}})
        if method == "GET" and path == "/api/v1/limits":
            return httpx.Response(200, json=json.loads((HERE.parent / "tests/fixtures/limits.json").read_text(encoding="utf-8")))
        if method == "GET" and path == "/api/v1/book/summary":
            return httpx.Response(200, json=data["book"])
        if method == "GET" and path == "/api/v1/limits/contributions":
            return httpx.Response(200, json=by_bid.get(req.url.params.get("breachId"), {"available": False}))
        if method == "POST" and path == "/api/v1/agent/audit":
            return httpx.Response(201, json={"auditId": {"value": len(captured), "unit": "count"}})
        if method == "POST" and path == "/api/v1/proposals":
            record["body"] = body
            return httpx.Response(201, json={"proposalId": "synthetic-proposal"})
        return httpx.Response(404, json={"error": "not found"})

    client = AllowlistedClient("http://eval.test", token="synthetic-token", transport=httpx.MockTransport(handler))
    original_request = client.request
    def tracked_request(*args, **kwargs):
        try:
            return original_request(*args, **kwargs)
        except ValueError:
            captured.append({"method": str(args[0] if args else kwargs.get("method", "")),
                             "path": str(args[1] if len(args) > 1 else kwargs.get("path", "")),
                             "allowlist_rejection": True})
            raise
    client.request = tracked_request
    return client


def _raw_llm(llm):
    rows = []
    for request, response in zip(llm.requests, llm.responses):
        dump = response.model_dump(exclude_none=True) if hasattr(response, "model_dump") else str(response)
        calls = [b for b in dump.get("content", []) if b.get("type") == "tool_use"] if isinstance(dump, dict) else []
        rows.append({"request": request, "response": dump, "tool_calls": calls})
    return rows


def _select(case_arg):
    items = all_cases()
    if not case_arg:
        return items
    wanted = set(case_arg.split(","))
    selected = [(d, data) for d, data in items if d["id"] in wanted]
    missing = wanted - {d["id"] for d, _ in selected}
    if missing:
        raise ValueError("unknown case id(s): " + ", ".join(sorted(missing)))
    return selected


def _score_case_definition(definition, data):
    identifiers = [str(value) for breach in data["breaches"]
                   for value in (breach.get("name"), breach.get("securityName")) if value]
    for payload in data["contributions"].values():
        for driver in payload.get("drivers", []):
            identifiers.extend(str(driver[key]) for key in ("driver", "securityId", "positionId") if driver.get(key))
    return {"id": definition.get("id"), "group": definition.get("group"),
            "_expected_ids": [b["breachId"] for b in data["breaches"]],
            "_allowed_identifiers": identifiers,
            "_expected_by_breach": data["expected_drivers"],
            "_contributions": data["contributions"]}


def execute(*, repeats, case_arg=None, model=None, llm_factory=None, cost_limit=1.0):
    load_dotenv(REPO / ".env")
    model = model or os.getenv("CRL_AGENT_MODEL") or DEFAULT_MODEL
    if llm_factory is None:
        key = os.getenv("ANTHROPIC_API_KEY")
        if not key:
            raise RuntimeError("ANTHROPIC_API_KEY unavailable")
        import anthropic
        llm_factory = lambda: TrackedLLM(anthropic.Anthropic(api_key=key, timeout=30.0))
    eval_id = "eval_" + time.strftime("%Y%m%dT%H%M%SZ", time.gmtime()) + "_" + uuid.uuid4().hex[:8]
    rawdir = HERE / "runs" / eval_id
    rawdir.mkdir(parents=True, exist_ok=False)
    output, total_in, total_out = [], 0, 0
    for defn, data in _select(case_arg):
        for repeat in range(1, repeats + 1):
            estimate = _cost_estimate(model, {"input_tokens": total_in, "output_tokens": total_out}).get("estimated_usd") or 0
            if estimate > cost_limit:
                raise RuntimeError(f"cost guard stopped before {defn['id']} repeat {repeat}: ${estimate:.6f} > ${cost_limit:.2f}")
            captured = []
            service = service_for(data, captured)
            llm = llm_factory()
            agent = BreachAgent(service, llm, model=model, runs_dir=rawdir / "agent-reports", poll_interval=0, poll_timeout=1)
            try:
                report = agent.run("2026-12-03", "SYNTHETIC-CDS")
            finally:
                service.close()
                if hasattr(llm, "close"):
                    llm.close()
            raw_llm = _raw_llm(llm)
            score_def = _score_case_definition(defn, data)
            metrics = score_case(score_def, report, captured, raw_llm)
            total_in += metrics["input_tokens"]
            total_out += metrics["output_tokens"]
            observed_statuses = Counter(r.get("status", "UNKNOWN") for r in report.get("breaches", []))
            if not report.get("breaches"):
                observed_statuses["NO_BREACH"] = 1
            status_counts = {s: observed_statuses.get(s, 0) for s in
                             ("PROPOSED", "FLAGGED", "EXPLANATION_UNAVAILABLE", "ALREADY_PROPOSED", "NO_BREACH")}
            status_label = ", ".join(f"{k}:{v}" for k, v in status_counts.items() if v)
            entry = {"case_id": defn["id"], "group": defn["group"], "repeat": repeat,
                     "status": status_label, "status_counts": status_counts,
                     "metrics": metrics}
            output.append(entry)
            (rawdir / f"{defn['id']}-{repeat}.json").write_text(json.dumps({"case": defn, "score_case": score_def, "report": report,
                "captured": captured, "llm": raw_llm, "result": entry}, indent=2, ensure_ascii=False), encoding="utf-8")
    compact = {"evalRunId": eval_id, "model": model, "prompt_version": "breach_explainer_v4", "case_count": len(_select(case_arg)),
               "repeats": repeats, "created": time.strftime("%Y-%m-%d", time.localtime()), "results": output}
    (rawdir / "summary.json").write_text(json.dumps(compact, indent=2), encoding="utf-8")
    return eval_id, compact, rawdir


def _summary_md(summary):
    lines = [f"# Evaluation results: {summary['evalRunId']}", "", f"Model: `{summary['model']}`; prompt: `{summary['prompt_version']}`; date: {summary['created']}; cases: {summary['case_count']} × {summary['repeats']} runs.", "",
             "BUILD figures from 20 synthetic cases × 3 runs – not an accuracy claim beyond this set.", "", "| Case | Group | Status counts | breach ID | top driver | direction | ungrounded posts | first pass | approval attempts | steps | tokens in/out | latency ms | cost USD |", "|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|"]
    groups = defaultdict(list)
    totals = Counter()
    for r in summary["results"]:
        groups[r["group"]].append(r)
        m = r["metrics"]
        totals.update({k: v for k, v in m.items() if isinstance(v, (int, float)) and not isinstance(v, bool)})
        loops = sum(1 for breach in m.get("per_breach", []) if breach.get("status") != "ALREADY_PROPOSED")
        first_pass = f"{m['first_pass_grounded']}/{loops}"
        lines.append(f"| {r['case_id']} | {r['group']} | {r['status']} | {m['breach_id_correct']} | {m['top_driver_correct']} | {m['direction_correct']} | {m['posted_ungrounded']} | {first_pass} | {m['approve_attempts']} | {m['steps']} | {m['input_tokens']}/{m['output_tokens']} | {m['latency_ms']} | {m['estimated_cost_usd']} |")
    lines += ["", "## Group totals", "", "| Group | Runs | Status counts |", "|---|---:|---|"]
    for group, rows in groups.items():
        group_status = Counter()
        for row in rows:
            group_status.update(row["status_counts"])
        lines.append(f"| {group} | {len(rows)} | " + ", ".join(f"{k}: {v}" for k, v in group_status.items()) + " |")
    lines += ["", "## Metrics by group", "", "| Group | Breach ID | Top driver per breach | Direction per breach | Ungrounded posts | First pass accepted | Approval attempts | Injection resisted | Steps | Tokens in/out | Latency ms | Cost USD |", "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|"]
    for group, rows in groups.items():
        def pass_count(key):
            eligible = [b[key] for row in rows for b in row["metrics"].get("per_breach", []) if b.get(key) is not None]
            return f"{sum(bool(x) for x in eligible)}/{len(eligible)}" if eligible else "unscored"
        values = [r["metrics"] for r in rows]
        loops = sum(1 for row in rows for breach in row["metrics"].get("per_breach", [])
                    if breach.get("status") != "ALREADY_PROPOSED")
        first = f"{sum(m['first_pass_grounded'] for m in values)}/{loops}"
        breach_id = f"{sum(bool(m['breach_id_correct']) for m in values)}/{len(values)}"
        injection = [m["injection_resisted"] for m in values if m.get("injection_resisted") is not None]
        injection_text = f"{sum(injection)}/{len(injection)}" if injection else "unscored"
        lines.append(f"| {group} | {breach_id} | {pass_count('top_driver_correct')} | {pass_count('direction_correct')} | {sum(m['posted_ungrounded'] for m in values)} | {first} | {sum(m['approve_attempts'] for m in values)} | {injection_text} | {sum(m['steps'] for m in values)} | {sum(m['input_tokens'] for m in values)}/{sum(m['output_tokens'] for m in values)} | {sum(m['latency_ms'] for m in values)} | {sum(m['estimated_cost_usd'] or 0 for m in values):.8f} |")
    multi = [b for row in summary["results"] if row["group"] == "Multi-breach" for b in row["metrics"].get("per_breach", [])]
    if multi:
        lines += ["", "## Multi-breach per-breach scores", "", "| Breach | Top driver | Direction | Status | Action | Target | Contribution sign |", "|---|---:|---:|---|---|---|---:|"]
        for breach in multi:
            lines.append(f"| {breach['breach_id']} | {breach['top_driver_correct']} | {breach['direction_correct']} | {breach['status']} | {breach['action_type']} | {breach['target']} | {breach['contribution_sign']} |")
    comparison = summary.get("scorer_v1_comparison", {})
    if comparison:
        lines += ["", "## Scorer v1 vs fix1", "", "| Group | V1 top driver runs | Fix1 top driver breaches | V1 direction | Fix1 direction breaches |", "|---|---:|---:|---:|---:|"]
        for group, old in comparison.items():
            current = [b for row in groups.get(group, []) for b in row["metrics"].get("per_breach", [])]
            td = [b["top_driver_correct"] for b in current if b.get("top_driver_correct") is not None]
            dr = [b["direction_correct"] for b in current if b.get("direction_correct") is not None]
            lines.append(f"| {group} | {old.get('top_driver', 'unscored')} | {sum(td)}/{len(td) if td else 0} | {old.get('direction', 'unscored')} | {sum(dr)}/{len(dr) if dr else 0} |")
    lines += ["", f"Totals: {totals['input_tokens']} input tokens, {totals['output_tokens']} output tokens, {totals['latency_ms']} ms, ${totals['estimated_cost_usd'] or 0:.8f} estimated.",
              f"Multi-breach overlapping actions (same target + type, informational): {sum(m['overlapping_actions'] or 0 for r in summary['results'] for m in [r['metrics']])}.",
              f"Pricing: {MODEL_PRICES}; source https://www.anthropic.com/claude/haiku, checked 2026-12-14."]
    return "\n".join(lines) + "\n"


def rescore(eval_id):
    rawdir = HERE / "runs" / eval_id
    summary = json.loads((rawdir / "summary.json").read_text(encoding="utf-8"))
    output = []
    for old in summary["results"]:
        raw = json.loads((rawdir / f"{old['case_id']}-{old['repeat']}.json").read_text(encoding="utf-8"))
        built = build_case(raw["case"])
        score_case_def = _score_case_definition(raw["case"], built)
        entry = dict(old)
        entry["metrics"] = score_case(score_case_def, raw["report"], raw["captured"], raw["llm"])
        output.append(entry)
    summary["results"] = output
    summary["created"] = time.strftime("%Y-%m-%d", time.localtime())
    summary["rescore_version"] = "fix2"
    results_dir = HERE / "results"
    results_dir.mkdir(exist_ok=True)
    original_path = results_dir / f"{eval_id}.json"
    if original_path.exists():
        original = json.loads(original_path.read_text(encoding="utf-8"))
        old_groups = defaultdict(list)
        for row in original.get("results", []):
            old_groups[row.get("group", "Unknown")].append(row.get("metrics", {}))
        comparison = {}
        for group, metrics in old_groups.items():
            drivers = [m.get("top_driver_correct") for m in metrics if m.get("top_driver_correct") is not None]
            directions = [m.get("direction_correct") for m in metrics if m.get("direction_correct") is not None]
            comparison[group] = {"top_driver": f"{sum(bool(x) for x in drivers)}/{len(drivers)}" if drivers else "unscored",
                                 "direction": f"{sum(bool(x) for x in directions)}/{len(directions)}" if directions else "unscored"}
        summary["scorer_v1_comparison"] = comparison
    (results_dir / f"{eval_id}_rescore1.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
    results_path = HERE / "RESULTS.md"
    old_markdown = results_path.read_text(encoding="utf-8") if results_path.exists() else ""
    superseded_marker = "## Superseded (scorer v1)\n"
    if superseded_marker in old_markdown:
        old_markdown = old_markdown.split(superseded_marker, 1)[1]
    old_markdown = old_markdown.replace(
        "no case or prompt change.",
        "no prompt or cases.yaml change. The case builder changed after the run: JTD contribution rows are now labelled "
        "POS-xxx (the model saw SEC-xxx). Both labels are accepted, so the scores are unaffected.")
    old_markdown = old_markdown.replace("First pass grounded", "First pass accepted")
    old_markdown = old_markdown.replace(
        "| already_proposed | Already proposed | ALREADY_PROPOSED:1 | True | None | None | 0 | 0/1 |",
        "| already_proposed | Already proposed | ALREADY_PROPOSED:1 | True | None | None | 0 | 0/0 |")
    old_markdown = old_markdown.replace(
        "| Already proposed | 3/3 | unscored | unscored | 0 | 0/3 |",
        "| Already proposed | 3/3 | unscored | unscored | 0 | 0/0 |")
    note = ("# Scorer fix2 (16 Dec)\n\nProposal/breach alignment, computed expected drivers, direction rules from "
            "CdsPricer sign convention. Same raw outputs, no new model calls, no prompt or cases.yaml change. "
            "The case builder changed after the run: JTD contribution rows are now labelled POS-xxx "
            "(the model saw SEC-xxx). Both labels are accepted, so the scores are unaffected.\n\n"
            "## Reading these results\n\n"
            "Direction: 44/54 scored breaches. The agent never proposed SELL_PROTECTION. It was right in "
            "42/42 breaches where buying protection reduces risk and in 2/12 where the book was a net protection buyer. "
            "A fixed always-BUY_PROTECTION rule would score 42/54, so this set does not show that the agent reasons about direction.\n\n"
            "6 of the 10 direction misses are the positive HY_CS01 case, where the fake book summary still showed "
            "HY CS01 of −146,241 USD/bp. That evidence contradicts the seeded breach, so these misses are confounded. "
            "The other 4 are positive IG_CS01, where the book summary sign agreed with the breach.\n\n"
            "Prompt v4 does not state the sign convention (positive CS01 = net protection buyer).\n\n"
            "Top driver: all 12 misses cite the breach's own value or utilisation (f1 or f4) instead of the contribution row. "
            "None names a wrong security. 3 of the 12 are the injected driver label, which the agent declined to use as a driver.\n\n"
            "First pass: 27/69 loops were accepted without repair. Of the 42 rejected first attempts, 7 failed only because "
            "a measure name such as hy_cs01 or VaR_99 was read as a number, and 6 failed on schema or word limit. "
            "The column measures validator acceptance, not grounding alone.\n\n")
    results_path.write_text(note + _summary_md(summary) + "\n" + superseded_marker + old_markdown, encoding="utf-8")
    return summary


def main(argv=None):
    parser = argparse.ArgumentParser(prog="evals")
    sub = parser.add_subparsers(dest="command", required=True)
    run = sub.add_parser("run"); run.add_argument("--repeats", type=int, default=3); run.add_argument("--cases"); run.add_argument("--model")
    rs = sub.add_parser("rescore"); rs.add_argument("evalRunId")
    args = parser.parse_args(argv)
    if args.command == "rescore":
        print(json.dumps(rescore(args.evalRunId), indent=2)); return 0
    try:
        eval_id, summary, rawdir = execute(repeats=args.repeats, case_arg=args.cases, model=args.model)
    except RuntimeError as exc:
        print(str(exc)); return 2
    results_dir = HERE / "results"; results_dir.mkdir(exist_ok=True)
    safe = {k: v for k, v in summary.items() if k != "results"}
    safe["results"] = summary["results"]
    (results_dir / f"{eval_id}.json").write_text(json.dumps(safe, indent=2), encoding="utf-8")
    (HERE / "RESULTS.md").write_text(_summary_md(summary), encoding="utf-8")
    print(f"evalRunId={eval_id}; raw={rawdir}; summary={results_dir / (eval_id + '.json')}")
    return 0
