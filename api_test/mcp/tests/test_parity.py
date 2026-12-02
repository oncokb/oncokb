"""Layer B: the same question through MCP tools/call and the REST endpoint of the same server must
give the same domain fields. Genome Nexus-dependent cases are marked genome_nexus and reported in
their own, non-required group."""
from __future__ import annotations

import pytest

from _runner import skip_unless_advertised
from bench.client import rest_get, tool_payload
from bench.parity import compare
from conftest import case_params


@pytest.mark.parametrize("case", case_params("parity"))
def test_parity(case, sdk, tools, base_url, record):
    skip_unless_advertised(case, tools)
    result = sdk.call_tool(case.tool, case.args, case_id=case.id)
    payload, is_error, text = tool_payload(result)
    rest_body, rest_response = rest_get(base_url, case.rest["path"], case.rest.get("params"), case.id)
    record["mcp_wire_bytes"] = sdk.last_wire_bytes
    record["rest_bytes"] = len(rest_response.content)
    assert not is_error, f"MCP tool error: {text[:300]}"

    if isinstance(payload, dict) and "oncokbLinks" in payload:
        # Provenance is MCP-only; check it on its own, outside the parity comparison.
        links = payload["oncokbLinks"]
        assert isinstance(links, dict), "oncokbLinks should be an object"
        if payload.get("geneExist"):
            assert links.get("gene"), f"curated gene should get a gene page link: {links}"
        assert all(str(v).startswith("https://www.oncokb.org/") for v in links.values()), links

    differences, same_order = compare(payload, rest_body, case.ignore)
    record["list_order_matched"] = same_order
    if differences:
        record["failures"] = differences
        pytest.fail(f"{case.id}: MCP and REST differ:\n  " + "\n  ".join(differences), pytrace=False)

    # Shared-field checks the case asserts on top of parity (both sides already agree).
    from bench.assertions import check
    for assertion in case.expect:
        problem = check(assertion, payload, False, text)
        assert problem is None, problem
