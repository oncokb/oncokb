from __future__ import annotations

import os
import sys
from pathlib import Path
from typing import Any

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from bench.client import SdkSession, rest_get  # noqa: E402
from bench.loader import load_cases  # noqa: E402
from bench.report import render_markdown, write_reports  # noqa: E402

CASES = load_cases()
_RECORDS: dict[str, dict[str, Any]] = {}
_META: dict[str, Any] = {"case_set_sha256": CASES.sha256, "case_files": list(CASES.files),
                         "demo_dump_sha256": CASES.demo_dump_sha256}


def _base_url() -> str:
    return os.environ.get("MCP_BENCH_BASE_URL", "http://localhost:18089").rstrip("/")


@pytest.fixture(scope="session")
def base_url() -> str:
    return _base_url()


@pytest.fixture(scope="session")
def mcp_url(base_url: str) -> str:
    return base_url + "/api/v1/mcp"


@pytest.fixture(scope="session")
def sdk(mcp_url: str):
    session = SdkSession(mcp_url).start()
    yield session
    session.close()


@pytest.fixture(scope="session")
def tools(sdk) -> dict[str, Any]:
    listed = sdk.run("tools/list", lambda s: s.list_tools())
    return {t.name: t for t in listed.tools}


@pytest.fixture(scope="session", autouse=True)
def server_meta(request, base_url: str):
    """Records data version and the active server build in the summary."""
    try:
        info, _ = rest_get(base_url, "/api/v1/info", None)
        _META["server"] = {
            "dataVersion": (info.get("dataVersion") or {}).get("version"),
            "appVersion": (info.get("appVersion") or {}).get("version"),
            "ncitVersion": info.get("ncitVersion"),
            "oncoTreeVersion": info.get("oncoTreeVersion"),
            "base_url": base_url,
        }
    except Exception as e:  # noqa: BLE001 - reported, the tests themselves will fail loudly
        _META["server"] = {"error": str(e), "base_url": base_url}
    yield


def case_params(case_set: str, group: str | None = None):
    cases = [c for c in CASES.by_set(case_set) if group is None or c.group == group]
    params = []
    for c in cases:
        marks = [getattr(pytest.mark, case_set)]
        if c.group == "genome_nexus":
            marks.append(pytest.mark.genome_nexus)
        if c.requires_args:
            marks.append(pytest.mark.compact)
        params.append(pytest.param(c, id=c.id, marks=marks))
    return params


@pytest.fixture
def record(request) -> dict[str, Any]:
    rec: dict[str, Any] = {"test": request.node.nodeid, "suite": request.node.module.__name__.split(".")[-1]}
    case = getattr(request.node, "callspec", None)
    if case is not None and "case" in case.params:
        c = case.params["case"]
        rec.update({"case_id": c.id, "case_set": c.case_set, "family": c.family, "group": c.group,
                    "tags": list(c.tags), "tool": c.tool, "source": c.source})
    _RECORDS[request.node.nodeid] = rec
    return rec


@pytest.hookimpl(hookwrapper=True)
def pytest_runtest_makereport(item, call):
    outcome = yield
    report = outcome.get_result()
    rec = _RECORDS.get(item.nodeid)
    if rec is None:
        rec = {"test": item.nodeid, "suite": item.module.__name__.split(".")[-1]}
        _RECORDS[item.nodeid] = rec
    if report.when == "call" or (report.when == "setup" and report.outcome != "passed"):
        rec["outcome"] = report.outcome
        if hasattr(report, "wasxfail"):
            rec["outcome"] = "xfailed" if report.outcome == "skipped" else "xpassed"
            rec["xfail_reason"] = report.wasxfail
        rec["duration_s"] = round(report.duration, 4)
        if report.outcome == "failed":
            rec["failure"] = str(report.longrepr)[-2000:]
        if rec["outcome"] == "skipped" and isinstance(report.longrepr, tuple):
            rec["skip_reason"] = report.longrepr[2]
    for marker in ("genome_nexus",):
        if item.get_closest_marker(marker):
            rec["group"] = marker


def pytest_sessionfinish(session, exitstatus):
    records = [r for r in _RECORDS.values() if "outcome" in r]
    _META["pytest_exit_status"] = int(exitstatus)
    _META["collected"] = session.testscollected
    summary = write_reports(records, _META)
    markdown = render_markdown(summary)
    step_summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if step_summary:
        with open(step_summary, "a", encoding="utf-8") as f:
            f.write(markdown)
    session.config._mcp_bench_markdown = markdown
    if session.testscollected == 0 or not records:
        # Never let an empty selection look like a green run.
        session.exitstatus = 5


def pytest_terminal_summary(terminalreporter, exitstatus, config):
    markdown = getattr(config, "_mcp_bench_markdown", None)
    if markdown:
        terminalreporter.write_sep("-", "mcp benchmark summary")
        terminalreporter.write(markdown)
