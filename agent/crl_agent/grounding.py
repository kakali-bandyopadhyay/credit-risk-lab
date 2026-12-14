import re

from .schemas import ProposalAction

FACT_TOKEN = re.compile(r"\{f:([A-Za-z0-9_-]+)\}")
NUMBER = re.compile(r"\d")
ALLOWED_LABELS = re.compile(
    r"\b(?:br_[A-Za-z0-9]+|SEC-\d+|POS-\d+|IG|HY|AA|A|BBB|BB|B|CCC|VAR_99|ES_975|"
    r"IG_CS01|HY_CS01|JTD_SINGLE_NAME|\d+Y)\b"
)
DISPLAY_DP = {"USD": 0, "USD/bp": 0, "bp": 1, "%": 2, "count": 0, "years": 2}


def validate_proposal(candidate, facts, breach, book_summary, contributions):
    """Return validator messages; an empty list means proposal is grounded and consistent."""
    messages = []
    try:
        proposal = ProposalAction.model_validate(candidate)
    except Exception as exc:
        return None, [f"invalid proposal schema: {exc}"]
    for key in FACT_TOKEN.findall(proposal.narrative):
        if key not in facts:
            messages.append(f"unknown fact key: {key}")
    for driver in proposal.top_drivers:
        if driver.fact_key not in facts:
            messages.append(f"unknown fact key: {driver.fact_key}")
    stripped = FACT_TOKEN.sub("", proposal.narrative)
    stripped = ALLOWED_LABELS.sub("", stripped)
    if NUMBER.search(stripped):
        messages.append("narrative contains a number without a fact key")

    action = proposal.action
    measure, name = breach.get("measure"), breach.get("name")
    sec_ids = set()
    for row in (contributions or {}).get("drivers", []):
        for key in ("securityId", "security_id"):
            if row.get(key):
                sec_ids.add(str(row[key]))
        driver = row.get("driver")
        if driver and re.fullmatch(r"SEC-[A-Za-z0-9_-]+", str(driver)):
            sec_ids.add(str(driver))
    allowed_targets = sec_ids | {str(name)}
    if measure == "JTD_SINGLE_NAME":
        allowed_targets = {str(name)}
    elif measure in {"IG_CS01", "HY_CS01"}:
        allowed_targets |= {"IG" if measure == "IG_CS01" else "HY"}
    elif measure in {"VAR_99", "ES_975"}:
        allowed_targets = sec_ids
        if action.type == "NO_ACTION":
            allowed_targets.add("")
    if action.type != "NO_ACTION" and action.target not in allowed_targets:
        messages.append("action target is inconsistent with breach and returned drivers")
    if action.type != "NO_ACTION":
        notional = action.notional.model_dump() if action.notional else {}
        try:
            amount = float(notional.get("value"))
        except (TypeError, ValueError):
            amount = -1
        gross = float((book_summary or {}).get("gross_notional", {}).get("value", 0))
        if notional.get("unit") != "USD" or amount <= 0 or amount > gross:
            messages.append("action notional must be positive USD no greater than gross notional")
        if action.tenorYears not in {1, 3, 5, 7, 10}:
            messages.append("action tenorYears must be an available service tenor")
    return proposal, messages


def rendered_narrative(text, facts):
    def replace(match):
        key = match.group(1)
        fact = facts[key]
        unit = fact.get("unit", "")
        value = fact.get("value")
        dp = DISPLAY_DP.get(unit, 2)
        try:
            shown = f"{float(value):,.{dp}f}"
        except (TypeError, ValueError):
            shown = str(value)
        return f"{shown} {unit}".strip()
    return FACT_TOKEN.sub(replace, text)
