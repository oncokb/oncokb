"""Strict loader for the versioned YAML case files.

A case file is a mapping with ``schema_version``, ``case_set``, ``families`` (the allowed family
names) and ``cases``. Loading fails loudly on anything unexpected: unknown keys, duplicate ids,
unknown families or assertion types, or assertion entries missing their required keys. The
case-set hash is a SHA-256 over the canonical JSON of every loaded file, so a report names exactly
which cases ran.
"""
from __future__ import annotations

import hashlib
import json
import re
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import yaml

SCHEMA_VERSION = 1
CASES_DIR = Path(__file__).resolve().parent.parent / "cases"
ID_PATTERN = re.compile(r"^[a-z0-9][a-z0-9_.-]*$")

# Assertion type -> (required keys, optional keys). "path" is a dotted path into the tool payload.
ASSERTIONS: dict[str, tuple[set[str], set[str]]] = {
    "equals": ({"path", "value"}, set()),
    "one_of": ({"path", "values"}, set()),
    "contains_text": ({"path", "value"}, set()),
    "matches": ({"path", "pattern"}, set()),
    "present": ({"path"}, set()),
    "absent": ({"path"}, set()),
    "is_null": ({"path"}, set()),
    "not_empty": ({"path"}, set()),
    "length": ({"path"}, {"eq", "min", "max"}),
    # Every listed value appears among the items' ``key`` values (or the items themselves, or a
    # mapping's keys).
    "includes": ({"path", "values"}, {"key"}),
    # Exactly this set of values, unordered.
    "set_equals": ({"path", "values"}, {"key"}),
    # Some / no array item matches every ``where`` path=value pair and, when given, has exactly
    # the ``drugs`` set as its regimen (drugs[].drugName, order ignored).
    "any_match": ({"path"}, {"where", "drugs"}),
    "none_match": ({"path"}, {"where", "drugs"}),
    # The tool call returned isError: true; ``contains`` is matched against its text.
    "tool_error": (set(), {"contains"}),
}

CASE_KEYS_REQUIRED = {"id", "family", "tool"}
CASE_KEYS_OPTIONAL = {
    "tags", "question", "source", "args", "expect", "rest", "ignore", "mcp_omits", "group", "note",
}
GROUPS = {"required", "genome_nexus"}
FILE_KEYS = {"schema_version", "case_set", "description", "demo_dump_sha256", "families", "cases"}


class CaseFileError(ValueError):
    pass


@dataclass(frozen=True)
class Case:
    id: str
    case_set: str
    family: str
    tool: str
    args: dict[str, Any]
    expect: tuple[dict[str, Any], ...]
    tags: tuple[str, ...] = ()
    question: str | None = None
    source: dict[str, Any] = field(default_factory=dict)
    rest: dict[str, Any] | None = None
    ignore: tuple[str, ...] = ()
    mcp_omits: dict[str, Any] = field(default_factory=dict)
    group: str = "required"
    note: str | None = None


@dataclass(frozen=True)
class CaseSet:
    cases: tuple[Case, ...]
    sha256: str
    files: tuple[str, ...]
    demo_dump_sha256: str | None

    def by_set(self, name: str) -> list[Case]:
        return [c for c in self.cases if c.case_set == name]


def _fail(where: str, problem: str) -> None:
    raise CaseFileError(f"{where}: {problem}")


def _validate_assertion(where: str, assertion: Any) -> None:
    if not isinstance(assertion, dict) or "type" not in assertion:
        _fail(where, "assertion must be a mapping with a 'type'")
    kind = assertion["type"]
    if kind not in ASSERTIONS:
        _fail(where, f"unknown assertion type {kind!r}")
    required, optional = ASSERTIONS[kind]
    keys = set(assertion) - {"type"}
    missing = required - keys
    if missing:
        _fail(where, f"{kind} assertion is missing {sorted(missing)}")
    extra = keys - required - optional
    if extra:
        _fail(where, f"{kind} assertion has unknown keys {sorted(extra)}")
    if kind == "length" and not keys & {"eq", "min", "max"}:
        _fail(where, "length assertion needs eq, min or max")
    if kind in {"any_match", "none_match"} and not keys & {"where", "drugs"}:
        _fail(where, f"{kind} needs where or drugs")
    if kind in {"one_of", "includes", "set_equals"} and not isinstance(assertion["values"], list):
        _fail(where, f"{kind} values must be a list")
    if kind == "matches":
        re.compile(assertion["pattern"])


def _load_file(path: Path, seen: set[str]) -> tuple[list[Case], dict[str, Any]]:
    raw = yaml.safe_load(path.read_text(encoding="utf-8"))
    name = path.name
    if not isinstance(raw, dict):
        _fail(name, "top level must be a mapping")
    extra = set(raw) - FILE_KEYS
    if extra:
        _fail(name, f"unknown top-level keys {sorted(extra)}")
    if raw.get("schema_version") != SCHEMA_VERSION:
        _fail(name, f"schema_version must be {SCHEMA_VERSION}")
    case_set = raw.get("case_set")
    if not isinstance(case_set, str) or not ID_PATTERN.match(case_set):
        _fail(name, "case_set must be a lower-case identifier")
    families = raw.get("families")
    if not isinstance(families, list) or not families or len(set(families)) != len(families):
        _fail(name, "families must be a non-empty list of unique names")
    cases_raw = raw.get("cases")
    if not isinstance(cases_raw, list) or not cases_raw:
        _fail(name, "cases must be a non-empty list")

    cases = []
    for index, item in enumerate(cases_raw):
        where = f"{name} case #{index + 1}"
        if not isinstance(item, dict):
            _fail(where, "case must be a mapping")
        missing = CASE_KEYS_REQUIRED - set(item)
        if missing:
            _fail(where, f"missing {sorted(missing)}")
        extra = set(item) - CASE_KEYS_REQUIRED - CASE_KEYS_OPTIONAL
        if extra:
            _fail(where, f"unknown keys {sorted(extra)}")
        case_id = item["id"]
        where = f"{name} case {case_id!r}"
        if not isinstance(case_id, str) or not ID_PATTERN.match(case_id):
            _fail(where, "id must match " + ID_PATTERN.pattern)
        if case_id in seen:
            _fail(where, "duplicate id")
        seen.add(case_id)
        if item["family"] not in families:
            _fail(where, f"family {item['family']!r} is not declared in families")
        args = item.get("args", {})
        if not isinstance(args, dict):
            _fail(where, "args must be a mapping")
        expect = item.get("expect", [])
        if not isinstance(expect, list):
            _fail(where, "expect must be a list")
        for assertion in expect:
            _validate_assertion(where, assertion)
        rest = item.get("rest")
        if rest is not None:
            if not isinstance(rest, dict) or not isinstance(rest.get("path"), str) or not rest["path"].startswith("/api/v1/"):
                _fail(where, "rest must be a mapping with a /api/v1/ path")
            if set(rest) - {"path", "params"}:
                _fail(where, "rest supports only path and params")
        if not expect and rest is None:
            _fail(where, "a case needs expect assertions or a rest comparison")
        group = item.get("group", "required")
        if group not in GROUPS:
            _fail(where, f"group must be one of {sorted(GROUPS)}")
        mcp_omits = item.get("mcp_omits", {})
        if not isinstance(mcp_omits, dict) or not all(
                isinstance(k, str) and (v is None or isinstance(v, (str, int, float, bool))) for k, v in mcp_omits.items()):
            _fail(where, "mcp_omits must map item field names to the scalar value REST must hold")
        if mcp_omits and rest is None:
            _fail(where, "mcp_omits is only for parity cases (with rest)")
        source = item.get("source", {})
        if not isinstance(source, dict):
            _fail(where, "source must be a mapping of dump row references")
        cases.append(Case(
            id=case_id,
            case_set=case_set,
            family=item["family"],
            tool=item["tool"],
            args=args,
            expect=tuple(expect),
            tags=tuple(item.get("tags", [])),
            question=item.get("question"),
            source=source,
            rest=rest,
            ignore=tuple(item.get("ignore", [])),
            mcp_omits=mcp_omits,
            group=group,
            note=item.get("note"),
        ))
    return cases, raw


def load_cases(directory: Path = CASES_DIR) -> CaseSet:
    files = sorted(directory.glob("*.yaml"))
    if not files:
        raise CaseFileError(f"no case files in {directory}")
    seen: set[str] = set()
    all_cases: list[Case] = []
    canonical = []
    dump_hashes = set()
    for path in files:
        cases, raw = _load_file(path, seen)
        all_cases.extend(cases)
        canonical.append({"file": path.name, "content": raw})
        if raw.get("demo_dump_sha256"):
            dump_hashes.add(raw["demo_dump_sha256"])
    if len(dump_hashes) > 1:
        raise CaseFileError(f"case files disagree on demo_dump_sha256: {sorted(dump_hashes)}")
    digest = hashlib.sha256(
        json.dumps(canonical, sort_keys=True, separators=(",", ":"), default=str).encode("utf-8")
    ).hexdigest()
    return CaseSet(
        cases=tuple(all_cases),
        sha256=digest,
        files=tuple(p.name for p in files),
        demo_dump_sha256=next(iter(dump_hashes), None),
    )
