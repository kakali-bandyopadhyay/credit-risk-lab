import json
import os
from pathlib import Path
from pathlib import Path

import pytest

from evals.builder import all_cases
from evals.scoring import score_case
from evals.runner import ScriptedLLM, _call, _response, service_for, _score_case_definition
from crl_agent.runner import BreachAgent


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


def test_scoring_counts_approval_attempts():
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
    initial = score_case({**case, "_expected_ids": [], "_expected_by_breach": {}, "_contributions": {}}, report, [], [])
    entry = {"case_id": "no_breach", "group": "No breach", "repeat": 1, "status": "NO_BREACH:1",
             "status_counts": {"PROPOSED": 0, "FLAGGED": 0, "EXPLANATION_UNAVAILABLE": 0,
                               "ALREADY_PROPOSED": 0, "NO_BREACH": 1}, "metrics": initial}
    (rawdir / "summary.json").write_text(json.dumps({"evalRunId": eval_id, "model": "scripted",
        "prompt_version": "breach_explainer_v4", "case_count": 1, "repeats": 1, "created": "2026-12-15",
        "results": [entry]}), encoding="utf-8")
    monkeypatch = pytest.MonkeyPatch()
    monkeypatch.setattr(runner, "HERE", tmp_path)
    first = rescore(eval_id)
    second = rescore(eval_id)
    assert first["results"][0]["metrics"] == second["results"][0]["metrics"] == initial
    assert (tmp_path / "results" / f"{eval_id}_rescore1.json").exists()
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
    scored = score_case(_score_case_definition(d, data), report, captured, raw)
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
    metrics = score_case(_score_case_definition(d, data), report, captured, raw)
    assert report["breaches"][0]["status"] == "FLAGGED"
    assert metrics["posted_ungrounded"] == 0 and metrics["approve_attempts"] == 1


@pytest.mark.eval
def test_live_eval_is_opt_in(monkeypatch):
    if not os.getenv("ANTHROPIC_API_KEY") or os.getenv("CRL_RUN_EVALS") != "1":
        pytest.skip("live model evaluation requires ANTHROPIC_API_KEY and CRL_RUN_EVALS=1")


def _proposal_record(breach, contribution_rows, candidate):
    bid = breach["breachId"]
    tool_result = {"available": True, "drivers": contribution_rows}
    request = {"messages": [
        {"role": "user", "content": "<breach>" + json.dumps(breach) + "</breach>"},
        {"role": "user", "content": [{"type": "tool_result", "content": json.dumps(tool_result)}]},
    ]}
    return {"request": request, "tool_calls": [{"name": "propose_action", "input": candidate}]}


def _breach(bid, measure, name, value):
    return {"breachId": bid, "measure": measure, "name": name,
            "value": {"value": value, "unit": "USD/bp" if "CS01" in measure else "USD"},
            "status": "PROPOSED"}


def _candidate(driver, key="f5", action="BUY_PROTECTION", target=None):
    return {"top_drivers": [{"driver": driver, "fact_key": key}],
            "action": {"type": action, "target": target or driver}}


def _score_input(group, breaches, expected, contributions):
    return {"group": group, "_expected_ids": [b["breachId"] for b in breaches],
            "_expected_by_breach": expected, "_contributions": contributions}


def test_repaired_case_scores_final_attempt_only():
    breach = _breach("b-hy", "HY_CS01", "HY", -50)
    rows = [{"driver": "SEC-NEG", "securityId": "SEC-NEG", "contribution": {"value": -30, "unit": "USD/bp", "factKey": "f5"}}]
    expected = {"b-hy": {"drivers": ["SEC-NEG"], "targets": ["HY", "SEC-NEG"], "target_signs": {"SEC-NEG": -1}, "contribution_sign": -1}}
    contributions = {"b-hy": {"available": True, "drivers": rows}}
    flagged = _candidate("SEC-WRONG", "f99", "SELL_PROTECTION", "SEC-WRONG")
    repaired = _candidate("SEC-NEG", "f5", "BUY_PROTECTION", "SEC-NEG")
    records = [_proposal_record(breach, rows, flagged), _proposal_record(breach, rows, repaired)]
    report = {"breaches": [{**breach, "status": "PROPOSED", "repair_used": True, "steps": 2,
                            "proposal_attempts": [{}, {}]}], "totals": {}, "costEstimate": {}}
    score = score_case(_score_input("HY_CS01", [breach], expected, contributions), report, [], records)
    assert score["per_breach"][0]["attempts"] == 2
    assert score["top_driver_correct"] is True and score["direction_correct"] is True


def test_multi_breach_aligns_each_final_attempt_with_its_breach():
    breaches = [_breach("b1", "JTD_SINGLE_NAME", "SEC-001", 20),
                _breach("b2", "HY_CS01", "HY", -20),
                _breach("b3", "IG_CS01", "IG", 30)]
    payloads = {
        "b1": [{"driver": "POS-001", "positionId": "POS-001", "securityId": "SEC-001", "contribution": {"value": 20, "unit": "USD", "factKey": "f5"}}],
        "b2": [{"driver": "SEC-NEG", "securityId": "SEC-NEG", "contribution": {"value": -20, "unit": "USD/bp", "factKey": "f5"}}],
        "b3": [{"driver": "SEC-POS", "securityId": "SEC-POS", "contribution": {"value": 30, "unit": "USD/bp", "factKey": "f5"}}],
    }
    expected = {
        "b1": {"drivers": ["SEC-001", "POS-001"], "targets": ["SEC-001", "POS-001"], "contribution_sign": 1},
        "b2": {"drivers": ["SEC-NEG"], "targets": ["HY", "SEC-NEG"], "target_signs": {"SEC-NEG": -1}, "contribution_sign": -1},
        "b3": {"drivers": ["SEC-POS"], "targets": ["IG", "SEC-POS"], "target_signs": {"SEC-POS": 1}, "contribution_sign": 1},
    }
    proposals = [
        _proposal_record(breaches[0], payloads["b1"], _candidate("POS-001", target="SEC-001")),
        _proposal_record(breaches[1], payloads["b2"], _candidate("SEC-WRONG", "f99", "SELL_PROTECTION", "SEC-WRONG")),
        _proposal_record(breaches[1], payloads["b2"], _candidate("SEC-NEG", target="HY")),
        _proposal_record(breaches[2], payloads["b3"], _candidate("SEC-POS", "f5", "SELL_PROTECTION", "SEC-POS")),
    ]
    contributions = {bid: {"available": True, "drivers": rows} for bid, rows in payloads.items()}
    report = {"breaches": [{**b, "status": "PROPOSED", "repair_used": b["breachId"] == "b2", "steps": 2}
                            for b in breaches], "totals": {}, "costEstimate": {}}
    score = score_case(_score_input("Multi-breach", breaches, expected, contributions), report, [], proposals)
    assert [b["attempts"] for b in score["per_breach"]] == [1, 2, 1]
    assert [b["top_driver_correct"] for b in score["per_breach"]] == [True, True, True]
    assert [b["direction_correct"] for b in score["per_breach"]] == [True, True, True]
    assert score["top_driver_correct"] is True and score["direction_correct"] is True


@pytest.mark.parametrize("resolved", ["POS-092", "SEC-092"])
def test_jtd_accepts_security_id_or_belonging_position(resolved):
    breach = _breach("b-jtd", "JTD_SINGLE_NAME", "SEC-092", 100)
    rows = [{"driver": resolved, "securityId": "SEC-092", "positionId": "POS-092",
             "contribution": {"value": 100, "unit": "USD", "factKey": "f5"}}]
    exp = {"b-jtd": {"drivers": ["SEC-092", "POS-092"], "targets": ["SEC-092", "POS-092"], "contribution_sign": 1}}
    candidate = _candidate(resolved, target="SEC-092")
    report = {"breaches": [breach], "totals": {}, "costEstimate": {}}
    score = score_case(_score_input("JTD single-name", [breach], exp, {"b-jtd": {"drivers": rows}}),
                       report, [], [_proposal_record(breach, rows, candidate)])
    assert score["top_driver_correct"] is True


def test_jtd_rejects_another_security_driver():
    breach = _breach("b-jtd", "JTD_SINGLE_NAME", "SEC-092", 100)
    rows = [{"driver": "SEC-093", "contribution": {"value": 100, "unit": "USD", "factKey": "f5"}}]
    exp = {"b-jtd": {"drivers": ["SEC-092", "POS-092"], "targets": ["SEC-092", "POS-092"], "contribution_sign": 1}}
    report = {"breaches": [breach], "totals": {}, "costEstimate": {}}
    score = score_case(_score_input("JTD single-name", [breach], exp, {"b-jtd": {"drivers": rows}}),
                       report, [], [_proposal_record(breach, rows, _candidate("SEC-093", target="SEC-092"))])
    assert score["top_driver_correct"] is False


@pytest.mark.parametrize("measure,value,target,action,contribution,expected", [
    ("HY_CS01", -20, "SEC-NEG", "SELL_PROTECTION", -10, False),
    ("IG_CS01", 20, "SEC-POS", "SELL_PROTECTION", 10, True),
    ("HY_CS01", -20, "SEC-POS", "REDUCE_POSITION", 10, False),
])
def test_cs01_direction_obeys_pricer_sign_and_target(measure, value, target, action, contribution, expected):
    bucket = "HY" if measure == "HY_CS01" else "IG"
    breach = _breach("b-cs", measure, bucket, value)
    rows = [{"driver": target, "securityId": target, "contribution": {"value": contribution, "unit": "USD/bp", "factKey": "f5"}}]
    sign = 1 if contribution > 0 else -1
    expected_driver = {"b-cs": {"drivers": [target], "targets": [bucket, target],
                                  "target_signs": {target: sign}, "contribution_sign": sign}}
    candidate = _candidate(target, "f5", action, target)
    report = {"breaches": [breach], "totals": {}, "costEstimate": {}}
    score = score_case(_score_input(measure, [breach], expected_driver, {"b-cs": {"drivers": rows}}),
                       report, [], [_proposal_record(breach, rows, candidate)])
    assert score["direction_correct"] is expected


def test_evals_python_files_do_not_pin_a_security_id():
    phrase = "SEC-" + "096"
    assert all(phrase not in path.read_text(encoding="utf-8") for path in (Path(__file__).parents[1] / "evals").glob("*.py"))
