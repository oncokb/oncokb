"""MCP vs REST parity: unwrap the MCP payload, drop MCP-only fields, then compare with the REST body
from the same server. Lists are compared as multisets (ordering is not part of the REST contract);
whether the order also matched is reported separately."""
from __future__ import annotations

import json
from typing import Any

MCP_ONLY_FIELDS = {"oncokbLinks"}


def _canon(value: Any) -> Any:
    if isinstance(value, dict):
        return {k: _canon(v) for k, v in value.items()}
    if isinstance(value, list):
        items = [_canon(v) for v in value]
        return sorted(items, key=lambda v: json.dumps(v, sort_keys=True))
    return value


def strip(value: Any, ignore: tuple[str, ...]) -> Any:
    if isinstance(value, dict):
        value = {k: v for k, v in value.items() if k not in MCP_ONLY_FIELDS}
        for path in ignore:
            _drop(value, path.split("."))
    return value


def _drop(node: Any, parts: list[str]) -> None:
    if not isinstance(node, dict) or not parts:
        return
    if len(parts) == 1:
        node.pop(parts[0], None)
    else:
        _drop(node.get(parts[0]), parts[1:])


def diff(a: Any, b: Any, path: str = "$", out: list[str] | None = None, limit: int = 20) -> list[str]:
    out = [] if out is None else out
    if len(out) >= limit:
        return out
    if isinstance(a, dict) and isinstance(b, dict):
        for key in sorted(set(a) | set(b)):
            if key not in a:
                out.append(f"{path}.{key}: only in REST")
            elif key not in b:
                out.append(f"{path}.{key}: only in MCP")
            else:
                diff(a[key], b[key], f"{path}.{key}", out, limit)
    elif isinstance(a, list) and isinstance(b, list):
        if len(a) != len(b):
            out.append(f"{path}: MCP has {len(a)} items, REST has {len(b)}")
        else:
            for i, (x, y) in enumerate(zip(a, b)):
                diff(x, y, f"{path}[{i}]", out, limit)
    elif a != b:
        out.append(f"{path}: MCP {str(a)[:80]!r} != REST {str(b)[:80]!r}")
    return out


def compare(mcp: Any, rest: Any, ignore: tuple[str, ...]) -> tuple[list[str], bool]:
    """Returns (differences after canonicalization, whether list order also matched)."""
    m, r = strip(mcp, ignore), strip(rest, ignore)
    return diff(_canon(m), _canon(r)), m == r
