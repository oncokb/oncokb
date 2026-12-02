from __future__ import annotations

from typing import Any

import pytest

from bench.assertions import check
from bench.client import tool_payload
from bench.loader import Case


def check_advertised(case: Case, tools: dict[str, Any]) -> None:
    """The case's tool and every argument it passes must be in tools/list; otherwise the case is
    stale (or the server dropped an argument) and fails rather than being skipped."""
    if case.tool not in tools:
        pytest.fail(f"tool {case.tool} is not listed by the server", pytrace=False)
    props = tools[case.tool].inputSchema.get("properties", {})
    unknown = sorted(set(case.args) - set(props))
    if unknown:
        pytest.fail(f"{case.id}: {case.tool} does not advertise arguments {unknown}", pytrace=False)


def run_assertions(case: Case, sdk, tools, record: dict[str, Any]) -> Any:
    check_advertised(case, tools)
    result = sdk.call_tool(case.tool, case.args, case_id=case.id)
    payload, is_error, text = tool_payload(result)
    record["is_error"] = is_error
    record["wire_bytes"] = sdk.last_wire_bytes
    failures = []
    for assertion in case.expect:
        problem = check(assertion, payload, is_error, text)
        record.setdefault("assertions", []).append({"type": assertion["type"], "path": assertion.get("path"),
                                                    "ok": problem is None})
        if problem:
            failures.append(problem)
    if failures:
        record["failures"] = failures
        pytest.fail(f"{case.id}: " + "; ".join(failures), pytrace=False)
    return payload
