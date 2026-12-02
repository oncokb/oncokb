"""MCP vs REST parity on the same server.

The MCP side is the full answer (``detail=full``; every page of a paged gene list). Before the
comparison, exactly these MCP-only additions are taken off, each checked on its own first:

- ``provenance`` (top level): data version, citation, disclaimer and oncokb.org links
- ``detail`` (top level of an annotation): must be ``"full"``
- ``genePage`` (each item of a paged gene list): an oncokb.org link
- ``truncation`` (top level, only when the result cap cut the answer): the cuts it lists are applied
  to the REST body (arrays to ``returnedCount`` items, strings to ``returnedChars`` plus the marker)
  after checking ``originalCount`` / ``originalChars`` against REST, so a capped answer is compared
  with the matching prefix of REST and the reported cut is verified rather than ignored
- the paging envelope of gene lists (``total``, ``offset``, ``returned`` ...): checked against REST
  by the paging walk, then dropped

Case-level ``ignore`` paths (dotted; ``[]`` means every list item) are for documented MCP shaping
only. Lists are compared as multisets; whether the order also matched is reported separately.
"""
from __future__ import annotations

import copy
import json
from typing import Any

PROVENANCE = "provenance"
TRUNCATION = "truncation"
STRING_MARKER = "... [truncated]"
ONCOKB_PREFIX = "https://www.oncokb.org/"
PAGE_ENVELOPE = {"total", "totalUnfiltered", "offset", "limit", "returned", "hasMore", "nextOffset",
                 "suggestedLimit", "evidenceIncluded"}


def _canon(value: Any) -> Any:
    if isinstance(value, dict):
        return {k: _canon(v) for k, v in value.items()}
    if isinstance(value, list):
        items = [_canon(v) for v in value]
        return sorted(items, key=lambda v: json.dumps(v, sort_keys=True))
    return value


def check_provenance(payload: Any, data_version: str | None) -> list[str]:
    """Problems with the MCP-only provenance object (empty when it is well formed)."""
    if not isinstance(payload, dict):
        return []
    prov = payload.get(PROVENANCE)
    if not isinstance(prov, dict):
        return [f"{PROVENANCE} is missing or not an object"]
    problems = []
    if data_version is not None and prov.get("dataVersion") != data_version:
        problems.append(f"{PROVENANCE}.dataVersion {prov.get('dataVersion')!r} != server {data_version!r}")
    for key in ("citation", "disclaimer"):
        if not isinstance(prov.get(key), str) or not prov[key]:
            problems.append(f"{PROVENANCE}.{key} is missing")
    links = prov.get("oncokbLinks", {})
    if not isinstance(links, dict):
        problems.append(f"{PROVENANCE}.oncokbLinks is not an object")
    else:
        problems += [f"{PROVENANCE}.oncokbLinks.{k} is not an oncokb.org link: {v!r}"
                     for k, v in links.items() if not str(v).startswith(ONCOKB_PREFIX)]
        if payload.get("geneExist") and not links.get("gene"):
            problems.append(f"curated gene has no {PROVENANCE}.oncokbLinks.gene")
    return problems


def _pointer(parts: str) -> list[str]:
    return [p.replace("~1", "/").replace("~0", "~") for p in parts.split("/")[1:]]


def apply_cuts(rest: Any, truncation: dict[str, Any]) -> tuple[Any, list[str]]:
    """Applies the cap's reported cuts to a copy of the REST body. Returns it with any mismatch
    between what the cut record claims and what REST actually has."""
    rest = copy.deepcopy(rest)
    problems = []
    if truncation.get("truncated") is not True:
        problems.append(f"{TRUNCATION}.truncated is not true")
    cuts = truncation.get("cuts")
    if not isinstance(cuts, dict) or not cuts:
        return rest, problems + [f"{TRUNCATION} has no cuts (the fallback replaced the whole result)"]
    for pointer, record in cuts.items():
        parts = _pointer(pointer)
        parent, node = None, rest
        try:
            for part in parts:
                parent = node
                node = node[int(part)] if isinstance(node, list) else node[part]
        except (KeyError, IndexError, ValueError, TypeError):
            problems.append(f"cut {pointer} does not exist in REST")
            continue
        key = int(parts[-1]) if isinstance(parent, list) else parts[-1]
        if isinstance(node, list):
            if record.get("originalCount") != len(node):
                problems.append(f"cut {pointer}: originalCount {record.get('originalCount')} != REST {len(node)}")
            parent[key] = node[: record.get("returnedCount", 0)]
        elif isinstance(node, str):
            if record.get("originalChars") != len(node):
                problems.append(f"cut {pointer}: originalChars {record.get('originalChars')} != REST {len(node)}")
            parent[key] = node[: record.get("returnedChars", 0)] + STRING_MARKER
        else:
            problems.append(f"cut {pointer} points at a {type(node).__name__} in REST")
    return rest, problems


def strip_mcp_only(payload: Any, paged: str | None) -> Any:
    if not isinstance(payload, dict):
        return payload
    payload = {k: v for k, v in payload.items() if k not in (PROVENANCE, TRUNCATION, "detail")}
    if paged:
        return [{k: v for k, v in item.items() if k != "genePage"} if isinstance(item, dict) else item
                for item in payload.get(paged, [])]
    return payload


def drop_ignored(value: Any, ignore: tuple[str, ...]) -> Any:
    value = copy.deepcopy(value)
    for path in ignore:
        _drop(value, path.split("."))
    return value


def _drop(node: Any, parts: list[str]) -> None:
    if not parts:
        return
    head, rest = parts[0], parts[1:]
    if head.endswith("[]"):
        items = node.get(head[:-2]) if isinstance(node, dict) and head[:-2] else node
        for item in items if isinstance(items, list) else []:
            if rest:
                _drop(item, rest)
        return
    if not isinstance(node, dict):
        return
    if not rest:
        node.pop(head, None)
    else:
        _drop(node.get(head), rest)


def diff(a: Any, b: Any, path: str = "$", out: list[str] | None = None, limit: int = 20) -> list[str]:
    out = [] if out is None else out
    if len(out) >= limit:
        return out
    if isinstance(a, dict) and isinstance(b, dict):
        for key in sorted(set(a) | set(b)):
            if key not in a:
                out.append(f"{path}.{key}: only in REST")
            elif key not in b:
                out.append(f"{path}.{key}: only in MCP")
            else:
                diff(a[key], b[key], f"{path}.{key}", out, limit)
    elif isinstance(a, list) and isinstance(b, list):
        if len(a) != len(b):
            out.append(f"{path}: MCP has {len(a)} items, REST has {len(b)}")
        else:
            for i, (x, y) in enumerate(zip(a, b)):
                diff(x, y, f"{path}[{i}]", out, limit)
    elif a != b:
        out.append(f"{path}: MCP {str(a)[:80]!r} != REST {str(b)[:80]!r}")
    return out


def compare(mcp: Any, rest: Any, ignore: tuple[str, ...] = ()) -> tuple[list[str], bool]:
    """Compares an already stripped MCP value with the REST body. Returns (differences after
    canonicalization, whether list order also matched)."""
    m, r = drop_ignored(mcp, ignore), drop_ignored(rest, ignore)
    return diff(_canon(m), _canon(r)), m == r


# ------------------------------------------------------------------ compact vs full
_COMPACT_QUERY = ("hugoSymbol", "entrezGeneId", "alteration", "hgvs", "alterationType", "svType", "consequence",
                  "tumorType", "referenceGenome", "hgvsInfo", "canonicalTranscript")
_COMPACT_SCALARS = ("geneExist", "variantExist", "alleleExist", "vus", "hotspot", "exon", "oncogenic",
                    "pathogenic", "penetrance", "highestSensitiveLevel", "highestResistanceLevel",
                    "highestDiagnosticImplicationLevel", "highestPrognosticImplicationLevel", "highestFdaLevel",
                    "variantSummary", "tumorTypeSummary", "dataVersion", "lastUpdate")


def _cancer_type_name(ct: dict[str, Any]) -> str | None:
    for value in (ct.get("name"), ct.get("subtype")):
        if isinstance(value, str) and value.strip():
            return value
    main = ct.get("mainType")
    return main.get("name") if isinstance(main, dict) else main


def _compact_treatment(t: dict[str, Any]) -> dict[str, Any]:
    level = t.get("level")
    out = {"drugs": " + ".join(d["drugName"] for d in t.get("drugs", [])),
           "evidence": "resistance" if str(level).startswith("LEVEL_R") else "sensitivity",
           "level": level, "fdaLevel": t.get("fdaLevel"),
           "cancerType": _cancer_type_name(t.get("levelAssociatedCancerType") or {})}
    if t.get("alterations"):
        out["alterations"] = t["alterations"]
    return {k: v for k, v in out.items() if v is not None}


def compact_subset_problems(compact: dict[str, Any], rest: dict[str, Any]) -> list[str]:
    """Every value the compact summary states must be what the full REST answer says; fields REST
    leaves null must be absent (or null) in the summary. With a treatmentLimit at least the
    treatment count, the compact treatments must be the REST treatments, reshaped."""
    problems = []
    if compact.get("detail") != "compact":
        problems.append(f"detail {compact.get('detail')!r} != 'compact'")
    for key in _COMPACT_SCALARS:
        want = rest.get(key)
        got = compact.get(key)
        if want is None or want == "":
            if got not in (None, ""):
                problems.append(f"{key}: compact {got!r}, REST {want!r}")
        elif got != want:
            problems.append(f"{key}: compact {got!r} != REST {want!r}")
    query = compact.get("query", {})
    for key in _COMPACT_QUERY:
        want = rest.get("query", {}).get(key)
        if want not in (None, "") and query.get(key) != want:
            problems.append(f"query.{key}: compact {query.get(key)!r} != REST {want!r}")
    effect = (rest.get("mutationEffect") or {}).get("knownEffect")
    if effect and compact.get("mutationEffect") != effect:
        problems.append(f"mutationEffect: compact {compact.get('mutationEffect')!r} != REST knownEffect {effect!r}")
    treatments = rest.get("treatments") or []
    resistance = sum(1 for t in treatments if str(t.get("level")).startswith("LEVEL_R"))
    counts = {"treatmentsTotal": len(treatments), "sensitiveTreatmentsTotal": len(treatments) - resistance,
              "resistanceTreatmentsTotal": resistance,
              "diagnosticImplicationsTotal": len(rest.get("diagnosticImplications") or []),
              "prognosticImplicationsTotal": len(rest.get("prognosticImplications") or [])}
    for key, want in counts.items():
        if compact.get(key) != want:
            problems.append(f"{key}: compact {compact.get(key)!r} != REST {want}")
    returned = compact.get("treatments") or []
    if compact.get("treatmentsReturned") != len(returned):
        problems.append(f"treatmentsReturned {compact.get('treatmentsReturned')} != {len(returned)} listed")
    if compact.get("treatmentsTruncated") != (len(returned) < len(treatments)):
        problems.append(f"treatmentsTruncated {compact.get('treatmentsTruncated')} with {len(returned)}/{len(treatments)}")
    expected = [_compact_treatment(t) for t in treatments]
    pool = [json.dumps(e, sort_keys=True) for e in expected]
    for t in returned:
        key = json.dumps(t, sort_keys=True)
        if key in pool:
            pool.remove(key)
        else:
            problems.append(f"compact treatment not in REST: {key[:160]}")
    return problems
