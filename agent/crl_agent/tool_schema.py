from copy import deepcopy

from .schemas import ProposalAction


STRICT_UNSUPPORTED_CONSTRAINTS = {
    "exclusiveMinimum",
    "maxItems",
    "maxLength",
    "minItems",
}
STRICT_NONSEMANTIC_OMISSIONS = {"default", "title"}


def _inline_refs(value, root):
    if isinstance(value, list):
        return [_inline_refs(item, root) for item in value]
    if not isinstance(value, dict):
        return value
    if "$ref" in value:
        reference = value["$ref"]
        prefix = "#/$defs/"
        if not reference.startswith(prefix):
            raise ValueError(f"unsupported proposal schema reference: {reference}")
        definition = root.get("$defs", {}).get(reference[len(prefix):])
        if definition is None:
            raise ValueError(f"missing proposal schema definition: {reference}")
        expanded = deepcopy(definition)
        expanded.update({key: item for key, item in value.items() if key != "$ref"})
        return _inline_refs(expanded, root)
    return {key: _inline_refs(item, root) for key, item in value.items() if key != "$defs"}


def _strictify(value, dropped):
    if isinstance(value, list):
        return [_strictify(item, dropped) for item in value]
    if not isinstance(value, dict):
        return value
    result = {}
    for key, item in value.items():
        if key in STRICT_UNSUPPORTED_CONSTRAINTS | STRICT_NONSEMANTIC_OMISSIONS:
            dropped.add(key)
            continue
        result[key] = _strictify(item, dropped)
    if result.get("type") == "object":
        properties = result.setdefault("properties", {})
        result["required"] = list(properties)
        result["additionalProperties"] = False
    return result


def build_proposal_input_schema():
    """Create an inlined strict schema from the same Pydantic model used to validate proposals."""
    pydantic_schema = ProposalAction.model_json_schema()
    inlined = _inline_refs(pydantic_schema, pydantic_schema)
    dropped = set()
    strict_schema = _strictify(inlined, dropped)
    return strict_schema, tuple(sorted(dropped))
