import json
import re
from collections.abc import Mapping

from .schemas import ProposalAction

FACT_TOKEN = re.compile(r"\{f:([A-Za-z0-9_-]+)\}")
BARE_FACT_TOKEN = re.compile(r"\{([A-Za-z0-9_-]+)\}")
NUMBER = re.compile(r"\d")
ID_LIKE = re.compile(r"(?<![A-Za-z0-9_-])(?:SEC-\d+|POS-\d+)(?![A-Za-z0-9_-])")
LABELS = {"IG", "HY", "AA", "A", "BBB", "BB", "B", "CCC", "VAR_99", "ES_975",
          "IG_CS01", "HY_CS01", "JTD_SINGLE_NAME", "CS01", "VaR", "ES", "JTD"}
TENORS = {"1Y", "3Y", "5Y", "7Y", "10Y"}
DISPLAY_DP = {"USD": 0, "USD/bp": 0, "bp": 1, "%": 2, "count": 0, "years": 2}


def collect_identifiers(value, seen_ids=None, seen_security_ids=None):
    """Collect exact security names and identifier-shaped values present in breach/tool data."""
    seen_ids = seen_ids if seen_ids is not None else set()
    seen_security_ids = seen_security_ids if seen_security_ids is not None else set()
    if isinstance(value, Mapping):
        for key, child in value.items():
            if isinstance(child, str):
                if key in {"securityName", "security_name"}:
                    seen_ids.add(child)
                if key in {"securityId", "security_id"}:
                    seen_ids.add(child)
                    seen_security_ids.add(child)
                if key in {"securityId", "security_id", "positionId", "position_id", "name", "driver"}:
                    for match in ID_LIKE.finditer(child):
                        seen_ids.add(match.group(0))
                        if match.group(0).startswith("SEC-"):
                            seen_security_ids.add(match.group(0))
            collect_identifiers(child, seen_ids, seen_security_ids)
    elif isinstance(value, (list, tuple)):
        for child in value:
            collect_identifiers(child, seen_ids, seen_security_ids)
    elif isinstance(value, str):
        for match in ID_LIKE.finditer(value):
            seen_ids.add(match.group(0))
            if match.group(0).startswith("SEC-"):
                seen_security_ids.add(match.group(0))
    return seen_ids, seen_security_ids


def _strip_allowed_identifiers(text, breach, seen_ids):
    exact = set(seen_ids or ()) | {str(breach.get("breachId", ""))} | LABELS | TENORS
    exact.discard("")
    if not exact:
        return text
    pattern = re.compile(r"(?<![A-Za-z0-9_])(?:" + "|".join(re.escape(s) for s in sorted(exact, key=len, reverse=True)) + r")(?![A-Za-z0-9_])")
    return pattern.sub("", text)


def _offending_numeric_tokens(text):
    tokens = []
    for raw in text.split():
        token = raw.strip("\"'“”‘’()[]{}<>,.;:!?`")
        if token and NUMBER.search(token) and token not in tokens:
            tokens.append(token)
    return tokens


def _normalize_known_bare_fact_tokens(candidate, facts):
    if not isinstance(candidate, Mapping) or not isinstance(candidate.get("narrative"), str):
        return candidate
    normalized = dict(candidate)

    def replace(match):
        key = match.group(1)
        return "{f:" + key + "}" if key in facts else match.group(0)

    normalized["narrative"] = BARE_FACT_TOKEN.sub(replace, candidate["narrative"])
    return normalized


def validate_proposal(candidate, facts, breach, book_summary, contributions,
                      seen_ids=None, seen_security_ids=None):
    """Return validator messages; an empty list means proposal is grounded and consistent."""
    messages = []
    candidate = _normalize_known_bare_fact_tokens(candidate, facts)
    try:
        proposal = ProposalAction.model_validate(candidate)
    except Exception as exc:
        errors = exc.errors() if hasattr(exc, "errors") else []
        if not errors:
            detail = re.sub(r"\d+", "", str(exc)).strip()
            return None, [f"invalid proposal schema: {type(exc).__name__}" + (f" ({detail})" if detail else "")]
        schema_messages = []
        for error in errors:
            location = ".".join("[]" if isinstance(part, int) else str(part) for part in error.get("loc", ()))
            kind = error.get("type", "")
            if kind == "missing":
                detail = "required field is missing"
            elif kind == "extra_forbidden":
                detail = "extra field is not permitted"
            elif kind == "literal_error":
                detail = "value is not one of the allowed options"
            elif kind in {"model_type", "dict_type"}:
                detail = "value must be an object"
            elif kind in {"string_type", "list_type", "float_type", "int_type"}:
                detail = "value has the wrong type"
            elif kind in {"string_too_long", "string_too_short", "too_long", "too_short"}:
                detail = "value exceeds a length or item-count constraint"
            else:
                detail = re.sub(r"\d+", "", error.get("msg", "value is invalid")).strip()
                detail = detail.removeprefix("Value error, ") or "value is invalid"
            path = f" at {location}" if location else ""
            schema_messages.append(f"invalid proposal schema{path}: {detail}")
        return None, schema_messages
    for key in FACT_TOKEN.findall(proposal.narrative):
        if key not in facts:
            messages.append(f"unknown fact key: {key}")
    for key in BARE_FACT_TOKEN.findall(proposal.narrative):
        if key.startswith("f") and key[1:].isdigit() and key not in facts:
            messages.append(f"unknown fact key: {key}")
    for driver in proposal.top_drivers:
        if driver.fact_key not in facts:
            messages.append(f"unknown fact key: {driver.fact_key}")
    stripped = FACT_TOKEN.sub("", proposal.narrative)
    stripped = _strip_allowed_identifiers(stripped, breach, seen_ids)
    offending_tokens = _offending_numeric_tokens(stripped)
    if offending_tokens:
        rendered_tokens = ", ".join(json.dumps(token, ensure_ascii=False) for token in offending_tokens)
        messages.append(f"narrative contains a number without a fact key: {rendered_tokens}")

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
        allowed_targets = set(seen_security_ids or ()) | {"IG", "HY"}
    if action.target not in allowed_targets:
        messages.append("action target is inconsistent with breach and returned drivers")
    notional = action.notional.model_dump()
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
