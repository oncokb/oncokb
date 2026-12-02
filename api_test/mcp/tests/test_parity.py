"""Layer B: the same question through MCP tools/call and the REST endpoint of the same server must
give the same domain fields. Annotation cases ask MCP for detail=full and paged gene lists are walked
to the end, so the comparison is against the whole answer; MCP-only fields are taken off explicitly
in bench.parity. A second check per annotation case verifies that the compact default is a faithful
summary of the same REST answer. Genome Nexus-dependent cases are marked genome_nexus and reported
in their own, non-required group."""
from __future__ import annotations

from typing import Any

import pytest

from _runner import check_advertised
from bench.client import rest_get, tool_payload
from bench.parity import (TRUNCATION, apply_cuts, check_gene_pages, check_omitted, check_provenance,
                          compact_summary_problems, compare, strip_mcp_only)
from conftest import _META, case_params

MAX_PAGES = 200


def _fail(case_id: str, record: dict[str, Any], what: str, problems: list[str]) -> None:
    record["failures"] = problems
    pytest.fail(f"{case_id}: {what}:\n  " + "\n  ".join(problems), pytrace=False)


def _data_version() -> str | None:
    return (_META.get("server") or {}).get("dataVersion")


def _walk_pages(sdk, case, tools, record) -> tuple[list[tuple[int, Any]], int, list[str]]:
    """Requests every page of a paged gene list, following nextOffset. Returns [(offset, page)], the
    page limit in force and provenance problems; the pages themselves are checked by
    bench.parity.check_gene_pages."""
    limit = case.args.get("limit", tools[case.tool].inputSchema["properties"]["limit"].get("default"))
    pages: list[tuple[int, Any]] = []
    problems: list[str] = []
    offset = 0
    while len(pages) < MAX_PAGES:
        result = sdk.call_tool(case.tool, {**case.args, "offset": offset}, case_id=case.id)
        page, is_error, text = tool_payload(result)
        assert not is_error, f"MCP tool error: {text[:300]}"
        pages.append((offset, page))
        problems += [f"page at offset {offset}: {p}" for p in check_provenance(page, _data_version())]
        next_offset = page.get("nextOffset") if isinstance(page, dict) else None
        if page.get("hasMore") is not True or not isinstance(next_offset, int) or next_offset <= offset:
            break
        offset = next_offset
    record["pages"] = len(pages)
    record["cut_pages"] = sum(1 for _, p in pages if isinstance(p, dict) and TRUNCATION in p)
    return pages, limit, problems


@pytest.mark.parametrize("case", case_params("parity"))
def test_parity(case, sdk, tools, base_url, record):
    check_advertised(case, tools)
    rest_body, rest_response = rest_get(base_url, case.rest["path"], case.rest.get("params"), case.id)
    record["rest_bytes"] = len(rest_response.content)
    paged = "limit" in tools[case.tool].inputSchema.get("properties", {})

    if paged:
        assert isinstance(rest_body, list), "REST gene list should be a JSON array"
        pages, limit, problems = _walk_pages(sdk, case, tools, record)
        mcp_genes_raw = [g for _, p in pages if isinstance(p, dict) for g in p.get("genes") or []]
        rest_body, omit_problems = check_omitted(rest_body, mcp_genes_raw, case.mcp_omits)
        genes, page_problems = check_gene_pages(
            pages, rest_body, limit, links_only_annotated=case.tool == "utils_cancerGeneList",
            # Only utils_allCuratedGenes takes includeEvidence (MCP default false); the cancer gene
            # list never includes evidence.
            evidence_included=case.args.get("includeEvidence", False) is True,
            filtered=bool({"hugoSymbols", "geneTypes"} & set(case.args)))
        problems += omit_problems + page_problems
        payload = {"genes": genes}
    else:
        result = sdk.call_tool(case.tool, case.args, case_id=case.id)
        payload, is_error, text = tool_payload(result)
        record["mcp_wire_bytes"] = sdk.last_wire_bytes
        assert not is_error, f"MCP tool error: {text[:300]}"
        problems = check_provenance(payload, _data_version())
        if case.tool.startswith("annotate_") and payload.get("detail") != "full":
            problems.append(f"detail {payload.get('detail')!r} != 'full' (parity compares full answers)")
        if isinstance(payload, dict) and TRUNCATION in payload:
            # The cap cut the answer: compare with the same cut applied to REST, after checking the
            # cut record against what REST actually returned.
            record["truncation_cuts"] = payload[TRUNCATION].get("cuts")
            rest_body, cut_problems = apply_cuts(rest_body, payload[TRUNCATION], strip_mcp_only(payload, None))
            problems += cut_problems
    if problems:
        _fail(case.id, record, "MCP-only fields or paging are wrong", problems)

    differences, same_order = compare(strip_mcp_only(payload, "genes" if paged else None), rest_body, case.ignore)
    record["list_order_matched"] = same_order
    if differences:
        _fail(case.id, record, "MCP and REST differ", differences)

    from bench.assertions import check
    for assertion in case.expect:
        problem = check(assertion, payload, False, "")
        assert problem is None, problem


ANNOTATION_CASES = [p for p in case_params("parity") if p.values[0].tool.startswith("annotate_")]


@pytest.mark.parametrize("case", ANNOTATION_CASES)
def test_compact_is_faithful_summary(case, sdk, tools, base_url, record):
    """The compact default (with every treatment requested) restates the full REST answer."""
    check_advertised(case, tools)
    args = {k: v for k, v in case.args.items() if k != "detail"}
    rest_body, _ = rest_get(base_url, case.rest["path"], case.rest.get("params"), case.id)
    result = sdk.call_tool(case.tool, {**args, "treatmentLimit": 50}, case_id=case.id)
    compact, is_error, text = tool_payload(result)
    assert not is_error, f"MCP tool error: {text[:300]}"
    assert TRUNCATION not in compact, f"compact answer was cut: {compact[TRUNCATION]}"
    assert len(rest_body.get("treatments") or []) <= 50, "case has more treatments than treatmentLimit allows"
    problems = compact_summary_problems(compact, rest_body, 50) + check_provenance(compact, _data_version())
    if problems:
        _fail(case.id, record, "compact summary disagrees with the full REST answer", problems)
