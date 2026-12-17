"""Per-case JSON records and an aggregate summary (counts by case set/family/group, response bytes,
latency p50/p95). Latency is recorded as a trend signal only; nothing gates on it."""
from __future__ import annotations

import json
import math
import os
import re
from collections import defaultdict
from pathlib import Path
from typing import Any

from .client import METRICS


def report_dir() -> Path:
    return Path(os.environ.get("MCP_BENCH_REPORT_DIR", Path(__file__).resolve().parent.parent / "reports"))


def percentile(values: list[float], pct: float) -> float | None:
    if not values:
        return None
    ordered = sorted(values)
    rank = max(0, math.ceil(pct / 100 * len(ordered)) - 1)
    return round(ordered[rank], 2)


def _stats(values: list[float]) -> dict[str, Any]:
    return {"n": len(values), "p50": percentile(values, 50), "p95": percentile(values, 95),
            "max": round(max(values), 2) if values else None}


def write_reports(records: list[dict[str, Any]], meta: dict[str, Any]) -> dict[str, Any]:
    out = report_dir()
    cases_dir = out / "cases"
    cases_dir.mkdir(parents=True, exist_ok=True)
    for record in records:
        safe = re.sub(r"[^A-Za-z0-9_.-]", "_", record["test"])
        (cases_dir / f"{safe}.json").write_text(json.dumps(record, indent=2, sort_keys=True, default=str))

    by_family: dict[str, dict[str, int]] = defaultdict(lambda: defaultdict(int))
    by_group: dict[str, dict[str, int]] = defaultdict(lambda: defaultdict(int))
    totals: dict[str, int] = defaultdict(int)
    for record in records:
        key = f"{record.get('case_set', record['suite'])}/{record.get('family', '-')}"
        by_family[key][record["outcome"]] += 1
        by_group[record.get("group", "required")][record["outcome"]] += 1
        totals[record["outcome"]] += 1

    latency: dict[str, list[float]] = defaultdict(list)
    wire: dict[str, list[int]] = defaultdict(list)
    result_bytes: dict[str, list[int]] = defaultdict(list)
    for m in METRICS.items:
        key = f"{m.kind}:{m.name}"
        latency[key].append(m.ms)
        if m.wire_bytes is not None:
            wire[key].append(m.wire_bytes)
        if m.result_bytes is not None:
            result_bytes[key].append(m.result_bytes)
    all_tool_ms = [m.ms for m in METRICS.items if m.kind == "mcp" and m.name not in {"initialize"}]

    summary = {
        **meta,
        "totals": dict(totals),
        "by_family": {k: dict(v) for k, v in sorted(by_family.items())},
        "by_group": {k: dict(v) for k, v in sorted(by_group.items())},
        "latency_ms": {
            "mcp_all_requests": _stats(all_tool_ms),
            "by_call": {k: _stats(v) for k, v in sorted(latency.items())},
        },
        "bytes": {
            k: {"n": len(v), "wire_total": sum(v), "wire_max": max(v),
                "result_total": sum(result_bytes.get(k, [])) or None}
            for k, v in sorted(wire.items())
        },
    }
    (out / "summary.json").write_text(json.dumps(summary, indent=2, sort_keys=True, default=str))
    return summary


def render_markdown(summary: dict[str, Any]) -> str:
    lines = ["## OncoKB MCP benchmark", ""]
    lines.append(f"- case-set sha256: `{summary.get('case_set_sha256')}`")
    lines.append(f"- server: {summary.get('server')}")
    lines.append(f"- totals: {summary['totals']}")
    lines.append("")
    lines.append("| case set / family | passed | failed | skipped | xfailed |")
    lines.append("| --- | --- | --- | --- | --- |")
    for key, counts in summary["by_family"].items():
        lines.append(f"| {key} | {counts.get('passed', 0)} | {counts.get('failed', 0)} | "
                     f"{counts.get('skipped', 0)} | {counts.get('xfailed', 0)} |")
    lat = summary["latency_ms"]["mcp_all_requests"]
    lines.append("")
    lines.append(f"MCP request latency (not gated): n={lat['n']} p50={lat['p50']} ms p95={lat['p95']} ms")
    return "\n".join(lines) + "\n"
