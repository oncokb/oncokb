"""Paging walk (PR #4285): page through the cancer gene list and check there are no gaps or
duplicates and that the pages add up to the total. Skipped when the server has no paging args."""
from __future__ import annotations

import pytest

from bench.client import tool_payload

pytestmark = [pytest.mark.compact]


def test_cancer_gene_list_pages_cover_list(sdk, tools, record):
    props = tools["utils_cancerGeneList"].inputSchema.get("properties", {})
    if not {"limit", "offset"} <= set(props):
        pytest.skip("server does not advertise utils_cancerGeneList limit/offset (needs PR #4285)")
    full, _, _ = tool_payload(sdk.run("tools/call", lambda s: s.call_tool("utils_cancerGeneList", {"limit": 1, "offset": 0})))
    total = full["total"]
    seen: list[str] = []
    offset, pages = 0, 0
    while True:
        page, is_error, text = tool_payload(sdk.call_tool("utils_cancerGeneList", {"limit": 200, "offset": offset}))
        assert not is_error, text
        assert page["offset"] == offset and page["total"] == total
        seen.extend(g["hugoSymbol"] for g in page["genes"])
        pages += 1
        if not page["hasMore"]:
            break
        offset = page["nextOffset"]
        assert pages < 100
    record["pages"] = pages
    assert len(seen) == total
    assert len(set(seen)) == len(seen), "duplicate genes across pages"
