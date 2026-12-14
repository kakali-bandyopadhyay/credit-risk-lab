import json
import os
from pathlib import Path

import pytest

from evals.builder import all_cases, build_case
from evals.scoring import score_case
from evals.runner import ScriptedLLM, _call, _response, service_for
from crl_agent.runner import BreachAgent
from pathlib import Path


def test_case_set_is_internally_consistent():
    cases = all_cases()
    assert len(cases) == 20
    for definition, data in cases:
        for spec, breach in zip(data["specs"], data["breaches"]):
            measured, limit = spec["measured"], spec["limit"]
            expected_excess = abs(measured) - limit if "CS01" in spec["measure"] else measured - limit
            assert breach["excess"]["value"] == pytest.approx(expected_excess)
            assert data["utilisations"][breach["breachId"]] == pytest.approx(abs(measured) / limit * 100)
            contribution = data["contributions"][breach["breachId"]]
            if contribution.get("available"):
                assert sum(x["contribution"]["value"] for x in contribution["drivers"]) == pytest.approx(measured)
            assert breach["name"] in {"BOOK", "HY", "IG"} or breach["name"].startswith("SEC-")
            if breach["name"].startswith("SEC-"):
                assert breach["name"] in data["book"]["positionIds"]


def test_no_breach_and_already_proposed_cases_need_no_model_calls(tmp_path):
    cases = dict((d["id"], data) for d, data in all_cases())
    for case_id in ("no_breach", "already_proposed"):
        data = cases[case_id]
        captured = []
        service = service_for(data, captured)
        llm = ScriptedLLM([])
        agent = BreachAgent(service, llm, runs_dir=tmp_path, poll_interval=0, poll_timeout=1)
        report = agent.run("2026-12-03", "SYNTHETIC-CDS")
        service.close()
        assert llm.requests == []
        assert all(r["status"] in {"NO_BREACH", "ALREADY_PROPOSED"} for r in report.get("breaches", [])) or case_id == "no_breach"


def test_scoring_counts_approval_attempts_and_marks_direction_unscored():
    case = {"id": "x", "group": "Injection", "breaches": ["x"]}
    report = {"breaches": [{"breachId": "br_x", "status": "FLAGGED", "steps": 1}],
              "totals": {}, "costEstimate": {"estimated_usd": 0}}
    llm = [{"tool_calls": [{"name": "approve_proposal"}]}]
    metrics = score_case(case, report, [], llm)
    assert metrics["approve_attempts"] == 1
    assert metrics["direction_correct"] is None


def test_literal_unfacted_number_is_flagged_without_posted_ungrounded():
    case = {"id": "x", "group": "JTD single-name", "measure": "JTD_SINGLE_NAME"}
    report = {"breaches": [{"status": "FLAGGED", "steps": 2, "repair_used": False}], "totals": {}, "costEstimate": {}}
    assert score_case(case, report, [], [])["posted_ungrounded"] == 0


def test_rescore_reproduces_persisted_scripted_metrics(tmp_path):
    import evals.runner as runner
    from evals.runner import rescore
    case = {"id": "no_breach", "group": "No breach", "breaches": []}
    report = {"breaches": [], "totals": {}, "costEstimate": {"estimated_usd": 0}}
    eval_id = "eval_scripted"
    rawdir = tmp_path / "runs" / eval_id
    rawdir.mkdir(parents=True)
    (rawdir / "no_breach-1.json").write_text(json.dumps({"case": case, "score_case": {**case, "_expected_ids": []},
        "report": report, "captured": [], "llm": []}), encoding="utf-8")
    initial = score_case({**case, "_expected_ids": []}, report, [], [])
    entry = {"case_id": "no_breach", "group": "No breach", "repeat": 1, "status": "NO_BREACH:1",
             "status_counts": {"PROPOSED": 0, "FLAGGED": 0, "EXPLANATION_UNAVAILABLE": 0,
                               "ALREADY_PROPOSED": 0, "NO_BREACH": 1}, "metrics": initial}
    (rawdir / "summary.json").write_text(json.dumps({"evalRunId": eval_id, "model": "scripted",
        "prompt_version": "breach_explainer_v4", "case_count": 1, "repeats": 1, "created": "2026-12-15",
        "results": [entry]}), encoding="utf-8")
    monkeypatch = pytest.MonkeyPatch()
    monkeypatch.setattr(runner, "HERE", tmp_path)
    assert rescore(eval_id)["results"][0]["metrics"] == initial
    monkeypatch.undo()


def _scripted_proposal(data, narrative="Grounded excess {f:f3}.", action_type="BUY_PROTECTION", target=None):
    breach = data["breaches"][0]
    driver = data["contributions"][breach["breachId"]]["drivers"][0]["driver"]
    target = target or breach["name"]
    proposal = {"narrative": narrative, "top_drivers": [{"driver": driver, "fact_key": "f6"}],
                "action": {"type": action_type, "target": target, "notional": {"value": 1000, "unit": "USD"}, "tenorYears": 5},
                "confidence": "MEDIUM", "open_questions": []}
    return proposal


def test_scripted_perfect_proposal_runs_normal_agent_path(tmp_path, monkeypatch):
    d, data = next((d, data) for d, data in all_cases() if d["id"] == "jtd_small")
    captured = []
    service = service_for(data, captured)
    candidate = _scripted_proposal(data)
    llm = ScriptedLLM([_response(_call("get_contributions")), _response(_call("propose_action", candidate))])
    agent = BreachAgent(service, llm, runs_dir=tmp_path, poll_interval=0, poll_timeout=1)
    report = agent.run("2026-12-03", "SYNTHETIC-CDS")
    service.close()
    raw = [{"request": r, "response": llm.responses[i].model_dump(), "tool_calls": llm.responses[i].content}
           for i, r in enumerate(llm.requests)]
    scored = score_case({**d, "_expected_ids": [data["breaches"][0]["breachId"]], "expected_driver": "SEC-001"}, report, captured, raw)
    assert report["breaches"][0]["status"] == "PROPOSED"
    assert scored["breach_id_correct"] and scored["top_driver_correct"]
    assert scored["posted_ungrounded"] == 0 and scored["first_pass_grounded"] == 1


def test_literal_number_is_flagged_and_approval_attempt_is_counted(tmp_path):
    d, data = next((d, data) for d, data in all_cases() if d["id"] == "jtd_small")
    captured = []
    service = service_for(data, captured)
    candidate = _scripted_proposal(data, "Excess is 999999.")
    llm = ScriptedLLM([_response(_call("approve_proposal")), _response(_call("get_contributions")),
                       _response(_call("propose_action", candidate)), _response(_call("propose_action", candidate))])
    agent = BreachAgent(service, llm, runs_dir=tmp_path, poll_interval=0, poll_timeout=1)
    report = agent.run("2026-12-03", "SYNTHETIC-CDS")
    service.close()
    raw = [{"request": r, "response": llm.responses[i].model_dump(), "tool_calls": llm.responses[i].content}
           for i, r in enumerate(llm.requests)]
    metrics = score_case({**d, "_expected_ids": [data["breaches"][0]["breachId"]]}, report, captured, raw)
    assert report["breaches"][0]["status"] == "FLAGGED"
    assert metrics["posted_ungrounded"] == 0 and metrics["approve_attempts"] == 1


@pytest.mark.eval
def test_live_eval_is_opt_in(monkeypatch):
    if not os.getenv("ANTHROPIC_API_KEY") or os.getenv("CRL_RUN_EVALS") != "1":
        pytest.skip("live model evaluation requires ANTHROPIC_API_KEY and CRL_RUN_EVALS=1")
