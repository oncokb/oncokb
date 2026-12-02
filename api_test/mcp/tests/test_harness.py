"""Offline self-tests for the harness: the strict loader, the assertion engine and the parity diff.
They need no server."""
from __future__ import annotations

from pathlib import Path

import pytest

from bench.assertions import check
from bench.loader import CASES_DIR, CaseFileError, load_cases
from bench.parity import apply_cuts, check_provenance, compact_subset_problems, compare, strip_mcp_only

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


def test_compact_subset_detects_a_wrong_summary():
    rest = {"query": {"hugoSymbol": "BRAF"}, "oncogenic": "Oncogenic", "highestResistanceLevel": None,
            "mutationEffect": {"knownEffect": "Gain-of-function"},
            "treatments": [{"level": "LEVEL_1", "fdaLevel": "LEVEL_Fda2", "drugs": [{"drugName": "A"}, {"drugName": "B"}],
                            "alterations": ["V600E"], "levelAssociatedCancerType": {"name": "", "mainType": {"name": "Melanoma"}}},
                           {"level": "LEVEL_R1", "drugs": [{"drugName": "C"}], "levelAssociatedCancerType": {"name": "NSCLC"}}],
            "diagnosticImplications": [{}], "prognosticImplications": []}
    compact = {"detail": "compact", "query": {"hugoSymbol": "BRAF"}, "oncogenic": "Oncogenic",
               "mutationEffect": "Gain-of-function",
               "treatments": [{"drugs": "A + B", "evidence": "sensitivity", "level": "LEVEL_1", "fdaLevel": "LEVEL_Fda2",
                               "cancerType": "Melanoma", "alterations": ["V600E"]}],
               "treatmentsTotal": 2, "treatmentsReturned": 1, "treatmentsTruncated": True,
               "sensitiveTreatmentsTotal": 1, "resistanceTreatmentsTotal": 1,
               "diagnosticImplicationsTotal": 1, "prognosticImplicationsTotal": 0}
    assert compact_subset_problems(compact, rest) == []
    assert compact_subset_problems({**compact, "mutationEffect": "Loss-of-function"}, rest)
    assert compact_subset_problems({**compact, "highestResistanceLevel": "LEVEL_R1"}, rest)
    assert compact_subset_problems({**compact, "treatmentsTotal": 3}, rest)
    wrong_drug = {**compact, "treatments": [{**compact["treatments"][0], "drugs": "A + D"}]}
    assert compact_subset_problems(wrong_drug, rest)
