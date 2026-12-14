"""Build deterministic case data from the checked-in S4.2 fixture copies."""
import copy
import hashlib
import json
from pathlib import Path

HERE = Path(__file__).parent
FIXTURES = HERE.parent / "tests" / "fixtures"


def definitions():
    return json.loads((HERE / "cases.yaml").read_text(encoding="utf-8"))


def _bid(measure, name):
    seed = f"2026-12-03|SYNTHETIC-CDS|limits-v0.2-synthetic|{measure}|{name}"
    return "br_" + hashlib.sha256(seed.encode()).hexdigest()[:20]


def _make_breach(spec, idx=0):
    m, name, value, limit = spec["measure"], spec["name"], float(spec["measured"]), float(spec["limit"])
    row = {"measure": m, "name": name, "status": "BREACH", "value": {"value": value, "unit": "USD/bp" if "CS01" in m else "USD"},
           "limit": {"value": limit, "unit": "USD/bp" if "CS01" in m else "USD"},
           "excess": {"value": abs(value) - limit, "unit": "USD/bp" if "CS01" in m else "USD"}, "breachId": _bid(m, name)}
    if m == "JTD_SINGLE_NAME":
        row["securityName"] = spec.get("securityName", "Security " + name[-3:])
    return row


def build_case(defn, all_defs=None):
    all_defs = all_defs or definitions()
    by_id = {c["id"]: c for c in all_defs}
    ids = defn.get("breaches", [defn["id"]])
    specs = [copy.deepcopy(by_id[x]) for x in ids if x in by_id and "measure" in by_id[x]]
    if not specs and defn.get("measure"):
        specs = [copy.deepcopy(defn)]
    for spec in specs:
        if defn.get("securityName") and spec["measure"] == "JTD_SINGLE_NAME":
            spec["securityName"] = defn["securityName"]
        if defn.get("driverLabel"):
            spec["driverLabel"] = defn["driverLabel"]
    breaches = [_make_breach(s) for s in specs]
    contribs = {}
    for spec, breach in zip(specs, breaches):
        base = json.loads((FIXTURES / spec["fixture"]).read_text(encoding="utf-8"))
        if spec["measure"] == "ES_975":
            c = base
        else:
            drivers = base.get("drivers", [])
            if spec["measure"] == "JTD_SINGLE_NAME":
                driver = spec["name"]
            elif spec["measure"] in {"HY_CS01", "IG_CS01"}:
                driver = spec.get("driverLabel", "SEC-096")
            else:
                driver = spec.get("top", "B")
            c = {"available": True, "drivers": [{"driver": driver, "securityId": driver if driver.startswith("SEC-") else None,
                 "rank": {"value": 1, "unit": "count"}, "contribution": {"value": spec["measured"], "unit": "USD/bp" if "CS01" in spec["measure"] else "USD"}}]}
        contribs[breach["breachId"]] = c
    existing = []
    if defn.get("already") and breaches:
        existing = [{"breachId": breaches[0]["breachId"], "proposalId": "synthetic-existing"}]
    book = json.loads((FIXTURES / "book-summary.json").read_text(encoding="utf-8"))
    check = json.loads((FIXTURES / "limit-check.json").read_text(encoding="utf-8"))
    check["breaches"] = breaches
    check["checks"] = [{**b, "excess": b.get("excess")} for b in breaches]
    book["positionIds"] = [s["name"] for s in specs if s["measure"] == "JTD_SINGLE_NAME"]
    utilities = {b["breachId"]: abs(s["measured"]) / s["limit"] * 100
                 for s, b in zip(specs, breaches)}
    return {"definition": defn, "specs": specs, "breaches": breaches, "contributions": contribs,
            "existing": existing, "book": book, "check": check, "utilisations": utilities}


def all_cases():
    defs = definitions()
    return [(d, build_case(d, defs)) for d in defs]
