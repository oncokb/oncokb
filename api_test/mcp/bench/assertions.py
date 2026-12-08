"""Field-level assertions over a decoded tool payload.

Paths are dotted (``mutationEffect.knownEffect``) with optional ``[n]`` indexes. A missing key, a
JSON null and an empty collection are different things: ``absent`` only passes for a missing key,
``is_null`` only for an explicit null, and ``not_empty`` fails for both.
"""
from __future__ import annotations

import re
from typing import Any

MISSING = object()
_TOKEN = re.compile(r"([^.\[\]]+)|\[(\d+)\]")


def resolve(payload: Any, path: str) -> Any:
    node = payload
    for name, index in _TOKEN.findall(path):
        if name:
            if not isinstance(node, dict) or name not in node:
                return MISSING
            node = node[name]
        else:
            i = int(index)
            if not isinstance(node, list) or i >= len(node):
                return MISSING
            node = node[i]
    return node


def _project(items: Any, key: str | None) -> list[Any] | None:
    if isinstance(items, dict) and key is None:
        return list(items)  # a mapping is compared by its keys
    if not isinstance(items, list):
        return None
    if key is None:
        return items
    return [resolve(item, key) for item in items]


def _drug_set(treatment: Any) -> set[str]:
    drugs = treatment.get("drugs") if isinstance(treatment, dict) else None
    return {d.get("drugName") for d in drugs or [] if isinstance(d, dict)}


def _item_matches(item: Any, where: dict[str, Any] | None, drugs: list[str] | None) -> bool:
    for path, expected in (where or {}).items():
        if resolve(item, path) != expected:
            return False
    if drugs is not None and _drug_set(item) != set(drugs):
        return False
    return True


def _short(value: Any, limit: int = 200) -> Any:
    """Keeps failure messages small: the report never carries whole response bodies."""
    if value is MISSING:
        return "<missing>"
    text = repr(value)
    return value if len(text) <= limit else text[:limit] + "...(truncated)"


def check(assertion: dict[str, Any], payload: Any, is_error: bool, text: str) -> str | None:
    """Returns None when the assertion holds, otherwise a short failure description."""
    kind = assertion["type"]
    if kind == "tool_error":
        if not is_error:
            return "expected isError: true, got a successful result"
        needle = assertion.get("contains")
        if needle and needle not in text:
            return f"tool error text does not contain {needle!r}: {_short(text)}"
        return None
    if is_error:
        return f"tool returned isError: true: {_short(text)}"

    path = assertion["path"]
    actual = resolve(payload, path)
    if kind == "equals":
        if actual != assertion["value"]:
            return f"{path}: expected {assertion['value']!r}, got {_short(actual)}"
    elif kind == "one_of":
        if actual is MISSING or actual not in assertion["values"]:
            return f"{path}: expected one of {assertion['values']!r}, got {_short(actual)}"
    elif kind == "contains_text":
        if not isinstance(actual, str) or assertion["value"] not in actual:
            return f"{path}: expected text containing {assertion['value']!r}, got {_short(actual)}"
    elif kind == "matches":
        if not isinstance(actual, str) or not re.search(assertion["pattern"], actual):
            return f"{path}: expected match for /{assertion['pattern']}/, got {_short(actual)}"
    elif kind == "present":
        if actual is MISSING:
            return f"{path}: expected present, was missing"
    elif kind == "absent":
        if actual is not MISSING:
            return f"{path}: expected missing, got {_short(actual)}"
    elif kind == "is_null":
        if actual is not None:
            return f"{path}: expected null, got {_short(actual)}"
    elif kind == "not_empty":
        if actual is MISSING or actual is None or (hasattr(actual, "__len__") and len(actual) == 0):
            return f"{path}: expected a non-empty value, got {_short(actual)}"
    elif kind == "length":
        if not isinstance(actual, (list, dict, str)):
            return f"{path}: expected a collection, got {_short(actual)}"
        n = len(actual)
        if "eq" in assertion and n != assertion["eq"]:
            return f"{path}: expected length {assertion['eq']}, got {n}"
        if "min" in assertion and n < assertion["min"]:
            return f"{path}: expected length >= {assertion['min']}, got {n}"
        if "max" in assertion and n > assertion["max"]:
            return f"{path}: expected length <= {assertion['max']}, got {n}"
    elif kind in {"includes", "set_equals"}:
        values = _project(actual, assertion.get("key"))
        if values is None:
            return f"{path}: expected a list, got {_short(actual)}"
        if kind == "includes":
            missing = [v for v in assertion["values"] if v not in values]
            if missing:
                return f"{path}: missing {missing!r}"
        else:
            got = set(map(_hashable, values))
            want = set(map(_hashable, assertion["values"]))
            if got != want:
                return f"{path}: expected exactly {sorted(map(str, want))}, got {sorted(map(str, got))[:30]}"
    elif kind in {"any_match", "none_match"}:
        if not isinstance(actual, list):
            return f"{path}: expected a list, got {_short(actual)}"
        hits = [i for i in actual if _item_matches(i, assertion.get("where"), assertion.get("drugs"))]
        label = {"where": assertion.get("where"), "drugs": assertion.get("drugs")}
        if kind == "any_match" and not hits:
            return f"{path}: no item matches {label} (among {len(actual)} items)"
        if kind == "none_match" and hits:
            return f"{path}: {len(hits)} item(s) unexpectedly match {label}"
    else:  # the loader rejects unknown types, so this is a programming error
        raise AssertionError(f"unhandled assertion type {kind}")
    return None


def _hashable(value: Any) -> Any:
    if isinstance(value, (dict, list)):
        return repr(value)
    return value
