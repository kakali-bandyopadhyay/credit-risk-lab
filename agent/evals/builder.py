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
           "excess": {"value": abs(value) - limit if "CS01" in m else value - limit,
                      "unit": "USD/bp" if "CS01" in m else "USD"}, "breachId": _bid(m, name)}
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
                driver = "POS-" + spec["name"][-3:]
                security_id = spec["name"]
            elif spec["measure"] in {"HY_CS01", "IG_CS01"}:
                driver = spec.get("driverLabel") or (drivers[0].get("driver") if drivers else spec["name"])
                security_id = driver if str(driver).startswith("SEC-") else None
            else:
                driver = spec.get("top", "B")
                security_id = None
            position_id = driver if str(driver).startswith("POS-") else None
            c = {"available": True, "drivers": [{"driver": driver, "securityId": security_id,
                 "positionId": position_id, "rank": {"value": 1, "unit": "count"},
                 "contribution": {"value": spec["measured"], "unit": "USD/bp" if "CS01" in spec["measure"] else "USD"}}]}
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
    expected_drivers = {}
    for spec, breach in zip(specs, breaches):
        payload = contribs[breach["breachId"]]
        if spec["measure"] == "ES_975" or not payload.get("available"):
            expected_drivers[breach["breachId"]] = None
            continue
        rows = payload.get("drivers", [])
        if spec["measure"] == "JTD_SINGLE_NAME":
            allowed = {breach["name"]}
            for row in rows:
                allowed.update(str(row[key]) for key in ("securityId", "positionId", "driver") if row.get(key))
            expected_drivers[breach["breachId"]] = {"drivers": sorted(allowed), "targets": sorted(allowed),
                                                     "contribution_sign": 1 if spec["measured"] > 0 else -1,
                                                     "measured_sign": 1 if spec["measured"] > 0 else -1 if spec["measured"] < 0 else 0}
        else:
            ranked = [(abs(float(row.get("contribution", {}).get("value", 0))), row)
                      for row in rows if row.get("driver") is not None]
            best = max((v for v, _ in ranked), default=None)
            winners = [row for value, row in ranked if value == best] if best is not None else []
            direction_sign = 1 if spec["measured"] > 0 else -1 if spec["measured"] < 0 else 0
            targets = {breach["name"]}
            target_signs = {}
            for row in rows:
                value = float(row.get("contribution", {}).get("value", 0))
                row_sign = 1 if value > 0 else -1 if value < 0 else 0
                identifiers = {str(row[key]) for key in ("driver", "securityId", "positionId") if row.get(key)}
                for identifier in identifiers:
                    target_signs[identifier] = row_sign
                    if row_sign == direction_sign:
                        targets.add(identifier)
            expected_drivers[breach["breachId"]] = {
                "drivers": [str(winners[0]["driver"])] if len(winners) == 1 else [],
                "targets": sorted(targets),
                "target_signs": target_signs,
                "measured_sign": direction_sign,
                "contribution_sign": (1 if float(winners[0].get("contribution", {}).get("value", 0)) > 0 else -1)
                                     if len(winners) == 1 else None,
            }
    return {"definition": defn, "specs": specs, "breaches": breaches, "contributions": contribs,
            "expected_drivers": expected_drivers, "existing": existing, "book": book, "check": check,
            "utilisations": utilities}


def all_cases():
    defs = definitions()
    return [(d, build_case(d, defs)) for d in defs]
