"""Offline self-tests for the harness: the strict loader, the assertion engine and the parity diff.
They need no server."""
from __future__ import annotations

import inspect
import json
from pathlib import Path

import pytest

from bench.assertions import check
from bench.loader import CASES_DIR, CaseFileError, load_cases
from bench.assertions import check as check_assertion
from bench.parity import (apply_cuts, check_gene_pages, check_omitted, check_provenance, compact_summary_problems,
                          compare, gene_page_link, strip_mcp_only)

pytestmark = pytest.mark.harness


def write(tmp_path: Path, name: str, body: str) -> None:
    (tmp_path / name).write_text(body)


BASE = "schema_version: 1\ncase_set: s\nfamilies: [f]\ncases:\n"


def test_repository_cases_load():
    cases = load_cases(CASES_DIR)
    assert len(cases.sha256) == 64
    assert {c.case_set for c in cases.cases} >= {"gold", "parity", "compact"}
    assert len(cases.by_set("gold")) >= 40


def test_case_set_hash_is_stable(tmp_path):
    write(tmp_path, "a.yaml", BASE + "  - {id: a.1, family: f, tool: info, expect: [{type: present, path: x}]}\n")
    assert load_cases(tmp_path).sha256 == load_cases(tmp_path).sha256


@pytest.mark.parametrize("case, problem", [
    ("{id: a.1, family: f, tool: info, expect: [{type: present, path: x}]}\n"
     "  - {id: a.1, family: f, tool: info, expect: [{type: present, path: x}]}", "duplicate id"),
    ("{id: a.1, family: nope, tool: info, expect: [{type: present, path: x}]}", "not declared"),
    ("{id: a.1, family: f, tool: info, expect: [{type: fuzzy, path: x}]}", "unknown assertion type"),
    ("{id: a.1, family: f, tool: info, expect: [{type: equals, path: x}]}", "missing"),
    ("{id: a.1, family: f, tool: info, expect: [{type: equals, path: x, value: 1, extra: 2}]}", "unknown keys"),
    ("{id: a.1, family: f, tool: info}", "needs expect"),
    ("{id: A.1, family: f, tool: info, expect: [{type: present, path: x}]}", "id must match"),
    ("{id: a.1, family: f, tool: info, bogus: 1, expect: [{type: present, path: x}]}", "unknown keys"),
    ("{id: a.1, family: f, tool: info, group: other, expect: [{type: present, path: x}]}", "group"),
    # requires_args (the pre-#4285 skip gate) is gone; a stale case file must not load.
    ("{id: a.1, family: f, tool: info, requires_args: [detail], expect: [{type: present, path: x}]}", "unknown keys"),
])
def test_loader_rejects(tmp_path, case, problem):
    write(tmp_path, "a.yaml", BASE + "  - " + case + "\n")
    with pytest.raises(CaseFileError, match=problem):
        load_cases(tmp_path)


def test_missing_null_empty_are_distinct():
    payload = {"a": None, "b": [], "c": 1}
    assert check({"type": "absent", "path": "a"}, payload, False, "") is not None
    assert check({"type": "is_null", "path": "a"}, payload, False, "") is None
    assert check({"type": "is_null", "path": "z"}, payload, False, "") is not None
    assert check({"type": "not_empty", "path": "b"}, payload, False, "") is not None
    assert check({"type": "absent", "path": "z"}, payload, False, "") is None


def test_regimen_match_is_exact_set():
    payload = {"treatments": [{"level": "LEVEL_1", "drugs": [{"drugName": "A"}, {"drugName": "B"}]}]}
    hit = {"type": "any_match", "path": "treatments", "where": {"level": "LEVEL_1"}, "drugs": ["B", "A"]}
    sub = {"type": "any_match", "path": "treatments", "where": {"level": "LEVEL_1"}, "drugs": ["A"]}
    assert check(hit, payload, False, "") is None
    assert check(sub, payload, False, "") is not None


def test_tool_error_assertions():
    assert check({"type": "tool_error", "contains": "bad"}, None, True, "bad input") is None
    assert check({"type": "equals", "path": "x", "value": 1}, None, True, "boom") is not None
    assert check({"type": "tool_error"}, {"x": 1}, False, "") is not None


def test_parity_detects_differences_and_ignores_order():
    rest = {"x": 1, "items": [{"k": 1}, {"k": 2}]}
    mcp = {"x": 1, "items": [{"k": 2}, {"k": 1}], "provenance": {"dataVersion": "v"}, "detail": "full"}
    differences, same_order = compare(strip_mcp_only(mcp, None), rest)
    assert differences == [] and same_order is False
    differences, _ = compare({"x": 2, "items": []}, rest)
    assert any("$.x" in d for d in differences) and any("$.items" in d for d in differences)
    differences, _ = compare({"x": 1}, {"x": 1, "y": 2})
    assert differences == ["$.y: only in REST"]
    # MCP-only stripping is narrow: an unexpected extra MCP field is still a difference.
    differences, _ = compare(strip_mcp_only({"x": 1, "oncokbLinks": {}}, None), {"x": 1})
    assert differences == ["$.oncokbLinks: only in MCP"]


def test_parity_ignore_list_items_and_gene_pages():
    rest = [{"g": "A", "summary": ""}, {"g": "B", "summary": ""}]
    mcp = strip_mcp_only({"total": 2, "genes": [{"g": "A", "genePage": "u"}, {"g": "B"}]}, "genes")
    assert compare(mcp, rest, ("[].summary",))[0] == []
    assert compare(mcp, rest)[0] != []


def test_apply_cuts_checks_and_applies_the_reported_cut():
    rest = {"treatments": [1, 2, 3, 4], "summary": "x" * 300}
    cut, problems = apply_cuts(rest, {"truncated": True, "cuts": {
        "/treatments": {"originalCount": 4, "returnedCount": 2},
        "/summary": {"originalChars": 300, "returnedChars": 10}}})
    assert problems == [] and cut["treatments"] == [1, 2] and cut["summary"] == "x" * 10 + "... [truncated]"
    assert rest["treatments"] == [1, 2, 3, 4], "REST body must not be changed in place"
    _, problems = apply_cuts(rest, {"truncated": True, "cuts": {"/treatments": {"originalCount": 9, "returnedCount": 2}}})
    assert problems and "originalCount 9 != REST 4" in problems[0]
    _, problems = apply_cuts(rest, {"truncated": True, "message": "omitted"})
    assert problems and "no cuts" in problems[0]


def test_provenance_checks():
    good = {"geneExist": True, "provenance": {"dataVersion": "v7.1", "citation": "c", "disclaimer": "d",
                                              "oncokbLinks": {"gene": "https://www.oncokb.org/gene/BRAF"}}}
    assert check_provenance(good, "v7.1") == []
    assert check_provenance(good, "v7.2")
    assert check_provenance({"x": 1}, "v7.1") == ["provenance is missing or not an object"]
    bad = {"geneExist": True, "provenance": {**good["provenance"], "oncokbLinks": {"alteration": "http://evil"}}}
    assert len(check_provenance(bad, None)) == 2


def _rest_annotation():
    return {"query": {"hugoSymbol": "BRAF", "alteration": "V600E", "tumorType": None, "hgvs": ""},
            "oncogenic": "Oncogenic", "highestResistanceLevel": None, "tumorTypeSummary": "",
            "mutationEffect": {"knownEffect": "Gain-of-function"},
            "treatments": [{"level": "LEVEL_1", "fdaLevel": "LEVEL_Fda2", "drugs": [{"drugName": "A"}, {"drugName": "B"}],
                            "alterations": ["V600E"], "levelAssociatedCancerType": {"name": "", "mainType": {"name": "Melanoma"}}},
                           {"level": "LEVEL_R1", "drugs": [{"drugName": "C"}], "levelAssociatedCancerType": {"name": "NSCLC"}}],
            "diagnosticImplications": [{}], "prognosticImplications": []}


def _compact_annotation():
    return {"detail": "compact", "query": {"hugoSymbol": "BRAF", "alteration": "V600E"}, "oncogenic": "Oncogenic",
            "mutationEffect": "Gain-of-function",
            "treatments": [{"drugs": "A + B", "evidence": "sensitivity", "level": "LEVEL_1", "fdaLevel": "LEVEL_Fda2",
                            "cancerType": "Melanoma", "alterations": ["V600E"]},
                           {"drugs": "C", "evidence": "resistance", "level": "LEVEL_R1", "cancerType": "NSCLC"}],
            "treatmentsTotal": 2, "treatmentsReturned": 2, "treatmentsTruncated": False,
            "sensitiveTreatmentsTotal": 1, "resistanceTreatmentsTotal": 1,
            "diagnosticImplicationsTotal": 1, "prognosticImplicationsTotal": 0}


def test_compact_summary_detects_a_wrong_summary():
    rest, compact = _rest_annotation(), _compact_annotation()
    assert compact_summary_problems(compact, rest, 50) == []
    assert compact_summary_problems({**compact, "mutationEffect": "Loss-of-function"}, rest, 50)
    assert compact_summary_problems({**compact, "highestResistanceLevel": "LEVEL_R1"}, rest, 50)
    assert compact_summary_problems({**compact, "treatmentsTotal": 3}, rest, 50)
    wrong_drug = {**compact, "treatments": [{**compact["treatments"][0], "drugs": "A + D"}, compact["treatments"][1]]}
    assert compact_summary_problems(wrong_drug, rest, 50)
    # Validation errors must be kept unchanged, and an empty REST list left out.
    error = [{"type": "REFERENCE_ALLELE_MISMATCH", "message": "BRAF A600E: ..."}]
    assert compact_summary_problems(compact, {**rest, "errors": error}, 50), "dropped errors"
    assert compact_summary_problems({**compact, "errors": error}, {**rest, "errors": []}, 50), "invented errors"
    assert compact_summary_problems({**compact, "errors": [{"type": "OTHER"}]}, {**rest, "errors": error}, 50)
    assert compact_summary_problems({**compact, "errors": error}, {**rest, "errors": error}, 50) == []
    assert compact_summary_problems(compact, {**rest, "errors": []}, 50) == []
    # With a smaller treatmentLimit a prefix is fine, with consistent counts.
    one = {**compact, "treatments": compact["treatments"][:1], "treatmentsReturned": 1, "treatmentsTruncated": True}
    assert compact_summary_problems(one, rest, 1) == []


# ----------------------------------------------------------------------------- review fixes (#4286 r1)
# Each test feeds a bad response that the 9705c1f8 logic accepted and shows the new check rejects it.
# Where that logic no longer exists, _legacy_* reproduces it line for line.

def test_fix1_omitted_gene_fields_are_checked_not_just_ignored():
    rest = [{"hugoSymbol": "BRAF", "summary": "", "background": ""}]
    leaked = [{"hugoSymbol": "BRAF", "summary": "leaked evidence text", "background": ""}]   # MCP leaks evidence
    nonempty_rest = [{"hugoSymbol": "BRAF", "summary": "REST has text", "background": ""}]
    clean = [{"hugoSymbol": "BRAF"}]
    ignore = ("[].summary", "[].background")
    # Old: the case ignored both keys on both sides, so both bad responses compared equal.
    assert compare(leaked, rest, ignore)[0] == []
    assert compare(clean, nonempty_rest, ignore)[0] == []
    spec = {"summary": "", "background": ""}
    assert check_omitted(rest, leaked, spec)[1], "MCP must omit the fields"
    assert check_omitted(nonempty_rest, clean, spec)[1], "REST must hold exactly the stated value"
    assert check_omitted([{"hugoSymbol": "BRAF"}], clean, spec)[1], "REST must have the field"
    normalized, problems = check_omitted(rest, clean, spec)
    assert problems == [] and compare(clean, normalized)[0] == []


def _legacy_apply_array_cut(node, record):
    # 9705c1f8 apply_cuts for an array: only originalCount was checked, then node[:returnedCount].
    problems = [] if record.get("originalCount") == len(node) else ["originalCount"]
    return node[: record.get("returnedCount", 0)], problems


def test_fix2_cut_counts_must_be_valid_and_prefix_in_order():
    rest = {"treatments": [{"d": 1}, {"d": 2}, {"d": 3}, {"d": 4}]}
    # Negative returnedCount: the old slice silently kept 3 items, and nothing complained.
    kept, problems = _legacy_apply_array_cut(rest["treatments"], {"originalCount": 4, "returnedCount": -1})
    assert len(kept) == 3 and problems == []
    for bad in ({"originalCount": 4, "returnedCount": -1}, {"originalCount": 4, "returnedCount": 5},
                {"originalCount": 4, "returnedCount": True}, {"originalCount": "4", "returnedCount": 2}):
        _, problems = apply_cuts(rest, {"truncated": True, "cuts": {"/treatments": bad}})
        assert problems and "non-negative integers" in problems[0], bad
    # Reordered prefix: the old multiset comparison accepted it.
    reordered = {"treatments": [{"d": 2}, {"d": 1}]}
    cut = {"truncated": True, "cuts": {"/treatments": {"originalCount": 4, "returnedCount": 2}}}
    old_rest, old_problems = apply_cuts(rest, cut)            # no MCP side given: the old behavior
    assert old_problems == [] and compare(reordered, old_rest)[0] == []
    _, problems = apply_cuts(rest, cut, reordered)
    assert problems == ["cut /treatments: the items MCP kept are not the REST prefix in order"]
    assert apply_cuts(rest, cut, {"treatments": [{"d": 1}, {"d": 2}]})[1] == []
    # Wrong item count kept by MCP versus the record.
    assert apply_cuts(rest, cut, {"treatments": [{"d": 1}]})[1]


def test_fix2_braf_fixture_pins_30_to_13():
    case = next(c for c in load_cases().cases if c.id == "compact.cap.full-detail-reports-treatment-cut")
    bad = {"detail": "full", "mutationEffect": {"knownEffect": "Gain-of-function"}, "provenance": {"dataVersion": "v7.1"},
           "truncation": {"truncated": True, "maxBytes": 31744,
                          "cuts": {"/treatments": {"originalCount": 30, "returnedCount": 12}}},
           "treatments": [{}] * 12}
    old_expect = [{"type": "present", "path": "truncation.cuts./treatments.returnedCount"},
                  {"type": "length", "path": "treatments", "min": 1, "max": 29}]
    assert all(check_assertion(a, bad, False, "") is None for a in old_expect)
    assert any(check_assertion(a, bad, False, "") for a in case.expect)
    good = {**bad, "truncation": {**bad["truncation"], "cuts": {"/treatments": {"originalCount": 30, "returnedCount": 13}}},
            "treatments": [{}] * 13}
    assert all(check_assertion(a, good, False, "") is None for a in case.expect)


def _gene(symbol, annotated=True):
    return {"hugoSymbol": symbol, "oncokbAnnotated": annotated}


def _page(offset, genes, total, limit=2, has_more=None, **extra):
    has_more = offset + len(genes) < total if has_more is None else has_more
    page = {"total": total, "totalUnfiltered": total, "offset": offset, "limit": limit, "returned": len(genes),
            "hasMore": has_more, "evidenceIncluded": False, "genes": [{**g, **({"genePage": gene_page_link(g["hugoSymbol"])}
                                                    if g.get("oncokbAnnotated") else {})} for g in genes]}
    if has_more and genes:
        page["nextOffset"] = offset + len(genes)
    page.update(extra)
    return page


def _legacy_walk_problems(pages):
    # 9705c1f8 _walk_pages: offset/returned per page, nextOffset continuity, first page's total only.
    problems, items = [], []
    for offset, page in pages:
        if page.get("offset") != offset or page.get("returned") != len(page.get("genes", [])):
            problems.append("offset/returned")
        items.extend(page.get("genes", []))
        if not page.get("hasMore"):
            break
        if page.get("nextOffset") != offset + len(page.get("genes", [])):
            problems.append("nextOffset")
            break
    if pages[0][1].get("total") != len(items):
        problems.append("total")
    return problems


def test_fix3_every_gene_page_is_checked():
    rest = [_gene("A"), _gene("B"), _gene("C", annotated=False)]
    good = [(0, _page(0, rest[:2], 3)), (2, _page(2, rest[2:], 3))]
    genes, problems = check_gene_pages(good, rest, 2, links_only_annotated=True, evidence_included=False)
    assert problems == [] and genes == rest
    bad_cases = {
        "hasMore missing": [(0, _page(0, rest[:2], 3)), (2, {k: v for k, v in _page(2, rest[2:], 3).items() if k != "hasMore"})],
        "hasMore not boolean": [(0, _page(0, rest[:2], 3)), (2, _page(2, rest[2:], 3, has_more=0))],
        "missing genePage": [(0, {**_page(0, rest[:2], 3), "genes": [_gene("A"), _gene("B")]}), (2, _page(2, rest[2:], 3))],
        "malformed genePage": [(0, {**_page(0, rest[:2], 3), "genes": [{**_gene("A"), "genePage": "http://x"}, {**_gene("B"), "genePage": gene_page_link("B")}]}), (2, _page(2, rest[2:], 3))],
        "total drifts on page 2": [(0, _page(0, rest[:2], 3)), (2, {**_page(2, rest[2:], 3), "total": 4})],
        "wrong genes on page 2": [(0, _page(0, rest[:2], 3)), (2, _page(2, [_gene("Z", annotated=False)], 3))],
    }
    for name, pages in bad_cases.items():
        assert _legacy_walk_problems(pages) == [], f"old walk should have accepted: {name}"
        assert check_gene_pages(pages, rest, 2, links_only_annotated=True, evidence_included=False)[1], f"new check must reject: {name}"
    # A cut page: its /genes cut must match the REST window (originalCount) and keep its prefix.
    cut_page = _page(0, rest[:1], 3, limit=2, suggestedLimit=1,
                     truncation={"truncated": True, "cuts": {"/genes": {"originalCount": 2, "returnedCount": 1}}})
    pages = [(0, cut_page), (1, _page(1, rest[1:], 3, limit=2))]
    assert check_gene_pages(pages, rest, 2, links_only_annotated=True, evidence_included=False)[1] == []
    lying = [(0, {**cut_page, "truncation": {"truncated": True, "cuts": {"/genes": {"originalCount": 7, "returnedCount": 1}}}}),
             (1, _page(1, rest[1:], 3, limit=2))]
    assert _legacy_walk_problems(lying) == []
    assert any("originalCount 7 != REST 2" in p for p in check_gene_pages(lying, rest, 2, links_only_annotated=True, evidence_included=False)[1])


def _legacy_compact_problems(compact, rest):
    # 9705c1f8 compact_subset_problems, treatment and empty-field parts.
    problems = []
    for key in ("highestResistanceLevel", "tumorTypeSummary"):
        if rest.get(key) in (None, "") and compact.get(key) not in (None, ""):
            problems.append(key)
    # (query fields were only compared when REST had a value, so a fabricated one was never checked)
    returned = compact.get("treatments") or []
    if compact.get("treatmentsReturned") != len(returned):
        problems.append("treatmentsReturned")
    if compact.get("treatmentsTruncated") != (len(returned) < len(rest["treatments"])):
        problems.append("treatmentsTruncated")
    pool = [json.dumps(t, sort_keys=True) for t in _compact_annotation()["treatments"]]
    for t in returned:
        k = json.dumps(t, sort_keys=True)
        if k in pool:
            pool.remove(k)
        else:
            problems.append("treatment")
    return problems


def test_fix4_compact_summary_must_be_complete_and_add_nothing():
    rest, good = _rest_annotation(), _compact_annotation()
    bad_cases = {
        # All treatments requested (treatmentLimit 50) and nothing cut, yet only one is listed;
        # the counts agree with the short list, so the old subset check passed it.
        "missing treatment": {**good, "treatments": good["treatments"][:1], "treatmentsReturned": 1,
                              "treatmentsTruncated": True},
        # A field empty in REST is filled in with an empty value.
        "blank field kept": {**good, "tumorTypeSummary": ""},
        # A query value REST does not have.
        "fabricated query value": {**good, "query": {**good["query"], "tumorType": "MEL"}},
    }
    for name, bad in bad_cases.items():
        assert _legacy_compact_problems(bad, rest) == [], f"old check should have accepted: {name}"
        assert compact_summary_problems(bad, rest, 50), f"new check must reject: {name}"
    assert compact_summary_problems({**good, "treatmentsReturned": 1}, rest, 50)
    assert compact_summary_problems({**good, "treatmentsTruncated": True}, rest, 50)
    no_effect = {**rest, "mutationEffect": {"knownEffect": ""}}
    assert compact_summary_problems(good, no_effect, 50), "mutationEffect must be absent when REST has none"
    assert compact_summary_problems({k: v for k, v in good.items() if k != "mutationEffect"}, no_effect, 50) == []


# ----------------------------------------------------------------------------- review fixes (#4286 r2)
# Each test passes on the r2 logic and fails on b78f4e9e's (checked by swapping in that parity.py).

def _gene_pages(pages, rest, limit, links_only_annotated, evidence_included):
    # check_gene_pages gained evidence_included in r2; b78f4e9e's signature lacks it.
    if "evidence_included" in inspect.signature(check_gene_pages).parameters:
        return check_gene_pages(pages, rest, limit, links_only_annotated=links_only_annotated,
                                evidence_included=evidence_included)
    return check_gene_pages(pages, rest, limit, links_only_annotated=links_only_annotated)


def test_r2_fix1_evidence_included_and_absent_gene_page():
    rest = [_gene("A"), _gene("B", annotated=False)]
    good = _page(0, rest, 2)
    assert "genePage" not in good["genes"][1]
    assert _gene_pages([(0, good)], rest, 2, True, False)[1] == []
    # (a) evidenceIncluded must equal the request, on every page, both ways.
    assert _gene_pages([(0, {**good, "evidenceIncluded": True})], rest, 2, True, False)[1]
    assert _gene_pages([(0, good)], rest, 2, True, True)[1]
    assert _gene_pages([(0, {k: v for k, v in good.items() if k != "evidenceIncluded"})], rest, 2, True, False)[1]
    # (b) a gene without a page link must not carry the key at all, not even as null.
    null_link = {**good, "genes": [good["genes"][0], {**good["genes"][1], "genePage": None}]}
    assert _gene_pages([(0, null_link)], rest, 2, True, False)[1]
    # ... and a linked gene must have it.
    no_link = {**good, "genes": [{k: v for k, v in good["genes"][0].items() if k != "genePage"}, good["genes"][1]]}
    assert _gene_pages([(0, no_link)], rest, 2, True, False)[1]


def test_r2_fix2_cut_pointers_must_be_valid_rfc6901():
    rest = {"treatments": [{"d": 1}, {"d": 2}, {"d": 3}], "rows": [[1, 2], [3, 4, 5]], "x~/y": [1, 2]}
    three = {"originalCount": 3, "returnedCount": 1}

    def problems(pointer, record=three):
        return apply_cuts(rest, {"truncated": True, "cuts": {pointer: record}})[1]

    assert problems("/treatments") == []
    assert problems("/rows/1") == []
    # b78f4e9e dropped everything before the first "/" and resolved negative indices from the end,
    # so these named a real array and were accepted.
    assert problems("bogus/treatments"), "a pointer must start with /"
    assert problems("/rows/-1"), "a negative index is not an RFC 6901 array index"
    for pointer in ("treatments", "", "/rows/01", "/rows/+1", "/rows/-", "/rows/2", "/treat~2ments", "/nope"):
        assert problems(pointer), f"pointer {pointer!r} must be rejected"
    # ~0 and ~1 decode to ~ and /: the member "x~/y" is spelled /x~0~1y.
    assert problems("/x~0~1y", {"originalCount": 2, "returnedCount": 1}) == []


def test_r2_fix3_string_cuts_count_utf16_code_units():
    clef = "\U0001D11E"                      # U+1D11E: one code point, two UTF-16 code units
    value = "ab" + clef + "cd" + "e" * 300   # Java length(): 2 + 2 + 2 + 300 = 306
    rest = {"s": value}
    # McpText.prefix(value, 3) would end inside the pair, so the cap keeps 2 units ("ab") ...
    cut = {"truncated": True, "cuts": {"/s": {"originalChars": 306, "returnedChars": 2}}}
    kept, problems = apply_cuts(rest, cut, {"s": "ab... [truncated]"})
    assert problems == [] and kept["s"] == "ab... [truncated]"
    # ... and keeping the whole pair is 4 units.
    cut4 = {"truncated": True, "cuts": {"/s": {"originalChars": 306, "returnedChars": 4}}}
    assert apply_cuts(rest, cut4, {"s": "ab" + clef + "... [truncated]"})[1] == []
    # Counting code points (305) is wrong for Java.
    assert apply_cuts(rest, {"truncated": True, "cuts": {"/s": {"originalChars": 305, "returnedChars": 2}}})[1]
    # A returned count that ends between the two halves of the pair never comes from McpText.prefix.
    assert apply_cuts(rest, {"truncated": True, "cuts": {"/s": {"originalChars": 306, "returnedChars": 3}}})[1]
    # An emoji at the very end of the kept text, the counts in Java units.
    emoji = "\U0001F600"
    v2 = "x" * 250 + emoji + "y" * 10      # 250 + 2 + 10 = 262 units
    cut5 = {"truncated": True, "cuts": {"/s": {"originalChars": 262, "returnedChars": 252}}}
    assert apply_cuts({"s": v2}, cut5, {"s": "x" * 250 + emoji + "... [truncated]"})[1] == []


def test_r2_fix4_compact_genomic_indicators_follow_core():
    rest = {**_rest_annotation(), "genomicIndicators": [{"name": "  Tumor suppressor "}, {"name": "Carrier\t"}]}
    good = {**_compact_annotation(), "genomicIndicators": ["Tumor suppressor", "Carrier"]}
    assert compact_summary_problems(good, rest, 50) == []                  # trimmed names
    untrimmed = {**good, "genomicIndicators": ["  Tumor suppressor ", "Carrier\t"]}
    assert compact_summary_problems(untrimmed, rest, 50)
    # Non-empty REST array whose names are all blank or missing: core emits an empty array.
    blank = {**_rest_annotation(), "genomicIndicators": [{"name": "   "}, {"name": None}, {}]}
    assert compact_summary_problems({**_compact_annotation(), "genomicIndicators": []}, blank, 50) == []
    assert compact_summary_problems(_compact_annotation(), blank, 50)    # leaving it out is wrong
    # Empty or missing REST array: the field is absent.
    for empty in ({**_rest_annotation(), "genomicIndicators": []}, _rest_annotation()):
        assert compact_summary_problems(_compact_annotation(), empty, 50) == []
        assert compact_summary_problems({**_compact_annotation(), "genomicIndicators": []}, empty, 50)
