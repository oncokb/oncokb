from __future__ import annotations

from typing import Any

import pytest

from bench.assertions import check
from bench.client import tool_payload
from bench.loader import Case


def skip_unless_advertised(case: Case, tools: dict[str, Any]) -> None:
    if case.tool not in tools:
        pytest.fail(f"tool {case.tool} is not listed by the server")
    if case.requires_args:
        props = tools[case.tool].inputSchema.get("properties", {})
        missing = [a for a in case.requires_args if a not in props]
        if missing:
            pytest.skip(f"server does not advertise {case.tool} arguments {missing} (needs PR #4285)")


def run_assertions(case: Case, sdk, tools, record: dict[str, Any]) -> Any:
    skip_unless_advertised(case, tools)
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
