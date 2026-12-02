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
from urllib.parse import quote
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


def _count(value: Any) -> bool:
    return isinstance(value, int) and not isinstance(value, bool) and value >= 0


def _resolve(node: Any, parts: list[str]) -> tuple[Any, Any, bool]:
    """(parent, node, found) for a JSON pointer split into parts."""
    parent = None
    try:
        for part in parts:
            parent = node
            node = node[int(part)] if isinstance(node, list) else node[part]
    except (KeyError, IndexError, ValueError, TypeError):
        return None, None, False
    return parent, node, True


def apply_cuts(rest: Any, truncation: dict[str, Any], mcp: Any = None) -> tuple[Any, list[str]]:
    """Applies the cap's reported cuts to a copy of the REST body and returns it with every problem
    found. Each cut record must hold non-negative integer counts with returned <= original, and its
    original size must be what REST actually has. When ``mcp`` (the MCP payload, already normalized
    to the REST item shape) is given, every cut value in it must equal the kept part of REST in
    order: an array is the first ``returnedCount`` REST items, a string the first
    ``returnedChars`` characters plus the marker."""
    rest = copy.deepcopy(rest)
    problems = []
    if truncation.get("truncated") is not True:
        problems.append(f"{TRUNCATION}.truncated is not true")
    cuts = truncation.get("cuts")
    if not isinstance(cuts, dict) or not cuts:
        return rest, problems + [f"{TRUNCATION} has no cuts (the fallback replaced the whole result)"]
    applied = []
    # Pass 1, in the order the cap made the cuts: validate each record and apply it to REST.
    for pointer, record in cuts.items():
        parts = _pointer(pointer)
        parent, node, found = _resolve(rest, parts)
        if not found or parent is None:
            problems.append(f"cut {pointer} does not exist in REST")
            continue
        key = int(parts[-1]) if isinstance(parent, list) else parts[-1]
        if isinstance(node, list):
            original, returned = record.get("originalCount"), record.get("returnedCount")
            unit = "Count"
        elif isinstance(node, str):
            original, returned = record.get("originalChars"), record.get("returnedChars")
            unit = "Chars"
        else:
            problems.append(f"cut {pointer} points at a {type(node).__name__} in REST")
            continue
        if not (_count(original) and _count(returned)) or returned > original:
            problems.append(f"cut {pointer}: original{unit} {original!r} / returned{unit} {returned!r} must be "
                            f"non-negative integers with returned <= original")
            continue
        if original != len(node):
            problems.append(f"cut {pointer}: original{unit} {original} != REST {len(node)}")
            continue
        parent[key] = node[:returned] if isinstance(node, list) else node[:returned] + STRING_MARKER
        applied.append((pointer, parts))
    # Pass 2, after all cuts: what MCP kept must be exactly the kept part of REST, in order.
    if mcp is not None:
        for pointer, parts in applied:
            _, want, _ = _resolve(rest, parts)
            _, got, found = _resolve(mcp, parts)
            if not found:
                problems.append(f"cut {pointer} does not exist in the MCP result")
            elif got != want:
                kind = "items" if isinstance(want, list) else "text"
                problems.append(f"cut {pointer}: the {kind} MCP kept are not the REST prefix in order")
    return rest, problems


def strip_mcp_only(payload: Any, paged: str | None) -> Any:
    if not isinstance(payload, dict):
        return payload
    payload = {k: v for k, v in payload.items() if k not in (PROVENANCE, TRUNCATION, "detail")}
    if paged:
        return [{k: v for k, v in item.items() if k != "genePage"} if isinstance(item, dict) else item
                for item in payload.get(paged, [])]
    return payload


def check_omitted(rest_items: list[Any], mcp_items: list[Any], omitted: dict[str, Any]) -> tuple[list[Any], list[str]]:
    """For fields MCP deliberately leaves out of each list item (``mcp_omits`` in a case): every MCP
    item must lack the field and every REST item must hold exactly the stated value (so neither a
    leaked field nor nonempty REST text can hide). Returns REST items without those fields."""
    problems = []
    for i, item in enumerate(mcp_items):
        leaked = sorted(k for k in omitted if isinstance(item, dict) and k in item)
        if leaked:
            problems.append(f"MCP item {i} ({item.get('hugoSymbol')}): {leaked} should be omitted")
    normalized = []
    for i, item in enumerate(rest_items):
        item = dict(item)
        for key, want in omitted.items():
            if key not in item:
                problems.append(f"REST item {i} ({item.get('hugoSymbol')}): {key} missing, expected {want!r}")
            elif item.pop(key) != want:
                problems.append(f"REST item {i} ({item.get('hugoSymbol')}): {key} is not {want!r}")
        normalized.append(item)
    return normalized, problems


def gene_page_link(hugo_symbol: str) -> str:
    """oncokb.org gene page link as core builds it (Spring encodePathSegment)."""
    return ONCOKB_PREFIX + "gene/" + quote(hugo_symbol.strip(), safe="!$&'()*+,;=:@-._~")


def check_gene_pages(pages: list[tuple[int, Any]], rest_items: list[Any], limit: int,
                     links_only_annotated: bool, filtered: bool = False) -> tuple[list[Any], list[str]]:
    """Checks every page of a gene-list walk against the REST list (already normalized with
    check_omitted). ``pages`` is [(requested offset, page payload)] in walk order. Each page must have
    a complete, consistent envelope, a correct genePage on every gene (only on oncokbAnnotated genes
    when ``links_only_annotated``), and genes equal, in order, to the REST window at its offset; a
    page the cap cut must report the cut of that window. Returns (all genes without genePage,
    problems)."""
    problems: list[str] = []
    genes_out: list[Any] = []
    total = len(rest_items)
    if not pages:
        return genes_out, ["no pages"]
    for n, (offset, page) in enumerate(pages):
        where = f"page {n} (offset {offset})"
        if not isinstance(page, dict):
            problems.append(f"{where}: not an object")
            continue
        genes = page.get("genes")
        has_more = page.get("hasMore")
        if not isinstance(genes, list):
            problems.append(f"{where}: genes is not a list")
            genes = []
        if not isinstance(has_more, bool):
            problems.append(f"{where}: hasMore {has_more!r} is not a boolean")
        for key, want in (("offset", offset), ("limit", limit), ("total", total), ("returned", len(genes))):
            if page.get(key) != want or isinstance(page.get(key), bool):
                problems.append(f"{where}: {key} {page.get(key)!r} != {want!r}")
        if not filtered and page.get("totalUnfiltered") != total:
            problems.append(f"{where}: totalUnfiltered {page.get('totalUnfiltered')!r} != REST {total}")
        stripped = []
        for gene in genes:
            gene = dict(gene)
            link = gene.pop("genePage", None)
            want = gene_page_link(gene.get("hugoSymbol", "")) if (
                not links_only_annotated or gene.get("oncokbAnnotated") is True) else None
            if link != want:
                problems.append(f"{where}: gene {gene.get('hugoSymbol')} genePage {link!r} != {want!r}")
            stripped.append(gene)
        window = {"genes": rest_items[offset:offset + limit]}
        if TRUNCATION in page:
            cuts = page[TRUNCATION].get("cuts") if isinstance(page[TRUNCATION], dict) else None
            if not isinstance(cuts, dict) or "/genes" not in cuts:
                problems.append(f"{where}: truncation has no /genes cut")
            window, cut_problems = apply_cuts(window, page[TRUNCATION], {"genes": stripped})
            problems += [f"{where}: {p}" for p in cut_problems]
            if page.get("suggestedLimit") != len(genes):
                problems.append(f"{where}: suggestedLimit {page.get('suggestedLimit')!r} != {len(genes)} returned")
        elif "suggestedLimit" in page:
            problems.append(f"{where}: suggestedLimit on a page that was not cut")
        if stripped != window["genes"]:
            problems.append(f"{where}: genes are not the REST genes {offset}..{offset + len(window['genes'])} in order")
        last = n == len(pages) - 1
        if has_more is True:
            if last:
                problems.append(f"{where}: the walk ended on a page with hasMore true")
            if not genes or page.get("nextOffset") != offset + len(genes):
                problems.append(f"{where}: nextOffset {page.get('nextOffset')!r} != {offset + len(genes)}")
            elif not last and pages[n + 1][0] != page["nextOffset"]:
                problems.append(f"{where}: the next page was requested at {pages[n + 1][0]}, not nextOffset")
        elif has_more is False:
            if not last:
                problems.append(f"{where}: hasMore false before the last page")
            if "nextOffset" in page:
                problems.append(f"{where}: nextOffset on the terminal page")
            if offset + len(genes) != total:
                problems.append(f"{where}: terminal page ends at {offset + len(genes)}, total is {total}")
        genes_out.extend(stripped)
    return genes_out, problems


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
_COMPACT_SCALARS = ("geneExist", "variantExist", "alleleExist", "vus", "VUS", "hotspot", "exon", "oncogenic",
                    "pathogenic", "penetrance", "highestSensitiveLevel", "highestResistanceLevel",
                    "highestDiagnosticImplicationLevel", "highestPrognosticImplicationLevel", "highestFdaLevel",
                    "variantSummary", "tumorTypeSummary", "dataVersion", "lastUpdate")
_COMPACT_COUNTS = ("treatmentsTotal", "treatmentsReturned", "treatmentsTruncated", "sensitiveTreatmentsTotal",
                   "resistanceTreatmentsTotal", "diagnosticImplicationsTotal", "prognosticImplicationsTotal")
_COMPACT_KEYS = set(_COMPACT_SCALARS) | set(_COMPACT_COUNTS) | {
    "detail", "query", "mutationEffect", "genomicIndicators", "treatments", PROVENANCE}


def _blank(value: Any) -> bool:
    """What core's compaction leaves out: a missing or null value, or a blank string."""
    return value is None or (isinstance(value, str) and not value.strip())


def _check_field(problems: list[str], name: str, compact: dict[str, Any], key: str, want: Any) -> None:
    if _blank(want):
        if key in compact:
            problems.append(f"{name}: compact has {compact[key]!r} but REST has none")
    elif key not in compact:
        problems.append(f"{name}: missing in compact, REST has {want!r}")
    elif compact[key] != want:
        problems.append(f"{name}: compact {compact[key]!r} != REST {want!r}")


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
    return {k: v for k, v in out.items() if not _blank(v)}


def compact_summary_problems(compact: dict[str, Any], rest: dict[str, Any], treatment_limit: int) -> list[str]:
    """The compact summary must restate the full REST answer and add nothing:

    - only known compact keys; every value equal to REST's, and a field REST leaves empty (missing,
      null or blank, in the query too) must be absent rather than filled in
    - counts that match REST, with treatmentsReturned the length of the list and treatmentsTruncated
      true exactly when fewer than all treatments are listed
    - the listed treatments are REST treatments, reshaped. When ``treatment_limit`` covers every
      REST treatment and the answer was not cut, they must be all of them (an equal multiset), not
      just a subset
    """
    problems = []
    if compact.get("detail") != "compact":
        problems.append(f"detail {compact.get('detail')!r} != 'compact'")
    extra = sorted(set(compact) - _COMPACT_KEYS - {TRUNCATION})
    if extra:
        problems.append(f"compact has fields REST has no counterpart for: {extra}")
    for key in _COMPACT_SCALARS:
        _check_field(problems, key, compact, key, rest.get(key))
    rest_query = rest.get("query") or {}
    query = compact.get("query")
    if not isinstance(query, dict):
        problems.append("query is missing or not an object")
        query = {}
    extra_query = sorted(set(query) - set(_COMPACT_QUERY))
    if extra_query:
        problems.append(f"query has unexpected fields {extra_query}")
    for key in _COMPACT_QUERY:
        _check_field(problems, f"query.{key}", query, key, rest_query.get(key))
    _check_field(problems, "mutationEffect", compact, "mutationEffect",
                 ((rest.get("mutationEffect") or {}).get("knownEffect") or "").strip() or None)
    indicators = [i.get("name") for i in rest.get("genomicIndicators") or [] if not _blank(i.get("name"))]
    _check_field(problems, "genomicIndicators", compact, "genomicIndicators", indicators or None)

    treatments = rest.get("treatments") or []
    returned = compact.get("treatments")
    if not isinstance(returned, list):
        problems.append("treatments is missing or not a list")
        returned = []
    resistance = sum(1 for t in treatments if str(t.get("level")).startswith("LEVEL_R"))
    counts = {"treatmentsTotal": len(treatments), "sensitiveTreatmentsTotal": len(treatments) - resistance,
              "resistanceTreatmentsTotal": resistance,
              "diagnosticImplicationsTotal": len(rest.get("diagnosticImplications") or []),
              "prognosticImplicationsTotal": len(rest.get("prognosticImplications") or []),
              "treatmentsReturned": len(returned), "treatmentsTruncated": len(returned) < len(treatments)}
    for key, want in counts.items():
        if compact.get(key) != want or type(compact.get(key)) is not type(want):
            problems.append(f"{key}: compact {compact.get(key)!r} != {want!r}")
    cut = TRUNCATION in compact
    if not cut and len(returned) != min(treatment_limit, len(treatments)):
        problems.append(f"{len(returned)} treatments listed, expected min(treatmentLimit {treatment_limit}, "
                        f"{len(treatments)} in REST)")
    pool = [json.dumps(_compact_treatment(t), sort_keys=True) for t in treatments]
    for t in returned:
        key = json.dumps(t, sort_keys=True)
        if key in pool:
            pool.remove(key)
        else:
            problems.append(f"compact treatment not in REST: {key[:160]}")
    if not cut and treatment_limit >= len(treatments) and pool:
        problems.append(f"{len(pool)} REST treatments missing from the compact list: {pool[0][:160]}")
    return problems
