"""Paging walk: page through the cancer gene list and check there are no gaps or duplicates, that
the pages add up to the total, and that pages the size cap cut still chain through nextOffset."""
from __future__ import annotations

import pytest

from bench.client import tool_payload

pytestmark = [pytest.mark.compact]


def test_cancer_gene_list_pages_cover_list(sdk, record):
    first, is_error, text = tool_payload(sdk.call_tool("utils_cancerGeneList", {"limit": 1, "offset": 0}))
    assert not is_error, text
    total = first["total"]
    seen: list[str] = []
    offset, pages, cut_pages = 0, 0, 0
    while True:
        # 500 is the largest page; the 32 KB cap cuts it, and the walk must follow nextOffset.
        page, is_error, text = tool_payload(sdk.call_tool("utils_cancerGeneList", {"limit": 500, "offset": offset}))
        assert not is_error, text
        assert page["offset"] == offset and page["total"] == total
        assert page["returned"] == len(page["genes"])
        if "truncation" in page:
            cut_pages += 1
            assert page["truncation"]["cuts"]["/genes"]["returnedCount"] == len(page["genes"])
            assert page.get("suggestedLimit") == len(page["genes"])
        seen.extend(g["hugoSymbol"] for g in page["genes"])
        pages += 1
        if not page["hasMore"]:
            assert "nextOffset" not in page
            break
        assert page["nextOffset"] == offset + len(page["genes"])
        offset = page["nextOffset"]
        assert pages < 200
    record["pages"] = pages
    record["cut_pages"] = cut_pages
    assert len(seen) == total
    assert len(set(seen)) == len(seen), "duplicate genes across pages"
    assert cut_pages > 0, "expected limit=500 pages to be cut by the 32 KB result cap"
