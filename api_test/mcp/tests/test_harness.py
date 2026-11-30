"""Offline self-tests for the harness: the strict loader, the assertion engine and the parity diff.
They need no server."""
from __future__ import annotations

from pathlib import Path

import pytest

from bench.assertions import check
from bench.loader import CASES_DIR, CaseFileError, load_cases
from bench.parity import compare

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
    mcp = {"x": 1, "items": [{"k": 2}, {"k": 1}], "oncokbLinks": {"gene": "https://www.oncokb.org/gene/X"}}
    differences, same_order = compare(mcp, rest, ())
    assert differences == [] and same_order is False
    differences, _ = compare({"x": 2, "items": []}, rest, ())
    assert any("$.x" in d for d in differences) and any("$.items" in d for d in differences)
    differences, _ = compare({"x": 1}, {"x": 1, "y": 2}, ())
    assert differences == ["$.y: only in REST"]
