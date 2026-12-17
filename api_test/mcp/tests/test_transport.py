"""Layer A, transport: Streamable HTTP semantics the SDK hides, checked with raw HTTP."""
from __future__ import annotations

import json
import os

import pytest

import httpx

from bench.client import GATEWAY_SECRET, GATEWAY_TOKEN_HEADER, METRICS, Metric, TIMEOUT, raw_post

pytestmark = pytest.mark.transport

VERSION = "2025-11-25"
ALLOWED_ORIGIN = os.environ.get("MCP_BENCH_ALLOWED_ORIGIN", "http://allowed.mcp-bench.test")


def initialize(version: str = VERSION, id_: int = 1) -> dict:
    return {"jsonrpc": "2.0", "id": id_, "method": "initialize",
            "params": {"protocolVersion": version, "capabilities": {},
                       "clientInfo": {"name": "oncokb-mcp-bench", "version": "0"}}}


def test_initialize_returns_json(mcp_url, record):
    r = raw_post(mcp_url, initialize(), name="initialize")
    assert r.status_code == 200
    assert r.headers["content-type"].split(";")[0].strip() == "application/json"
    body = r.json()
    assert body["id"] == 1 and body["result"]["protocolVersion"] == VERSION
    assert "mcp-session-id" not in {k.lower() for k in r.headers}


def test_initialized_notification_202_empty(mcp_url, record):
    r = raw_post(mcp_url, {"jsonrpc": "2.0", "method": "notifications/initialized"},
                 headers={"MCP-Protocol-Version": VERSION}, name="notifications/initialized")
    assert r.status_code == 202
    assert r.content == b""


def test_get_is_405(mcp_url, record):
    r = raw_post(mcp_url, None, method="GET", headers={"Accept": "text/event-stream"}, name="GET")
    assert r.status_code == 405
    assert "POST" in r.headers.get("allow", "")


def test_delete_is_405(mcp_url, record):
    r = raw_post(mcp_url, None, method="DELETE", name="DELETE")
    assert r.status_code == 405


def test_older_version_is_answered_with_ours(mcp_url, record):
    r = raw_post(mcp_url, initialize("2024-11-05"), name="initialize")
    assert r.status_code == 200
    assert r.json()["result"]["protocolVersion"] == VERSION


def test_malformed_version_is_rejected(mcp_url, record):
    r = raw_post(mcp_url, initialize("latest"), name="initialize")
    body = r.json()
    assert body["error"]["code"] == -32602
    assert body["error"]["data"]["supported"] == [VERSION]


def test_unsupported_version_header_400(mcp_url, record):
    r = raw_post(mcp_url, {"jsonrpc": "2.0", "id": 2, "method": "ping"},
                 headers={"MCP-Protocol-Version": "2024-11-05"}, name="ping")
    assert r.status_code == 400
    body = r.json()
    assert body["id"] == 2
    assert body["error"]["code"] == -32600
    assert body["error"]["data"]["supported"] == [VERSION]


def test_supported_version_header_ok(mcp_url, record):
    r = raw_post(mcp_url, {"jsonrpc": "2.0", "id": 3, "method": "ping"},
                 headers={"MCP-Protocol-Version": VERSION}, name="ping")
    assert r.status_code == 200 and r.json() == {"jsonrpc": "2.0", "id": 3, "result": {}}


def test_disallowed_origin_403(mcp_url, record):
    r = raw_post(mcp_url, initialize(), headers={"Origin": "http://evil.mcp-bench.test"}, name="initialize")
    assert r.status_code == 403
    assert r.json()["error"]["code"] == -32600


def test_allowed_origin_ok(mcp_url, record):
    r = raw_post(mcp_url, initialize(), headers={"Origin": ALLOWED_ORIGIN}, name="initialize")
    assert r.status_code == 200
    assert ALLOWED_ORIGIN in r.headers.get_list("access-control-allow-origin")


def test_allowed_origin_single_cors_header(mcp_url, record):
    # Exactly one value: the wildcard Tomcat CorsFilter must not add a second '*' (fixed in #4283).
    r = raw_post(mcp_url, initialize(), headers={"Origin": ALLOWED_ORIGIN}, name="initialize")
    assert r.headers.get_list("access-control-allow-origin") == [ALLOWED_ORIGIN]


def test_allowed_origin_preflight(mcp_url, record):
    r = raw_post(mcp_url, None, method="OPTIONS", name="OPTIONS",
                 headers={"Origin": ALLOWED_ORIGIN, "Access-Control-Request-Method": "POST"})
    assert r.status_code == 204
    assert "POST" in r.headers.get("access-control-allow-methods", "")
    assert "MCP-Protocol-Version" in r.headers.get("access-control-allow-headers", "")


def test_body_limit_413(mcp_url, record):
    big = initialize()
    big["params"]["clientInfo"]["padding"] = "x" * (64 * 1024 + 1)
    r = raw_post(mcp_url, big, name="initialize")
    assert r.status_code == 413
    assert r.json()["error"]["code"] == -32600


def test_batch_rejected(mcp_url, record):
    r = raw_post(mcp_url, [initialize()], name="batch")
    assert r.status_code == 400
    assert r.json()["error"]["code"] == -32600


def test_parse_error(mcp_url, record):
    r = raw_post(mcp_url, b"{not json", name="parse-error")
    assert r.status_code == 400
    assert r.json()["error"]["code"] == -32700


def test_unknown_method(mcp_url, record):
    r = raw_post(mcp_url, {"jsonrpc": "2.0", "id": 4, "method": "nope/nope"}, name="nope")
    assert r.status_code == 200
    assert r.json()["error"]["code"] == -32601


def test_tool_error_vs_protocol_error(mcp_url, record):
    # A tool-level failure is a successful JSON-RPC response with isError: true.
    r = raw_post(mcp_url, {"jsonrpc": "2.0", "id": 5, "method": "tools/call",
                           "params": {"name": "annotate_mutations_byHGVSg", "arguments": {}}}, name="tools/call")
    assert r.status_code == 200
    body = r.json()
    assert "error" not in body and body["result"]["isError"] is True
    r = raw_post(mcp_url, {"jsonrpc": "2.0", "id": 6, "method": "tools/call",
                           "params": {"name": "nope", "arguments": {}}}, name="tools/call")
    assert r.status_code == 200 and r.json()["error"]["code"] == -32602


def test_utf8_charset(mcp_url, record):
    r = raw_post(mcp_url, {"jsonrpc": "2.0", "id": 7, "method": "tools/list"}, name="tools/list")
    assert "utf-8" in r.headers["content-type"].lower()
    json.loads(r.content.decode("utf-8"))


# ---- gateway shared secret (X-OncoKB-Gateway-Token / mcp.gateway_secret) ----

WRONG_SECRET = "bench-only-wrong-gateway-secret-0000000000"
GATEWAY_FORBIDDEN = {"jsonrpc": "2.0", "id": None, "error": {"code": -32600, "message": "Forbidden."}}


def assert_gateway_forbidden(r: httpx.Response, supplied: str | None = None) -> None:
    assert r.status_code == 403
    assert r.json() == GATEWAY_FORBIDDEN
    assert not [h for h in r.headers if h.lower().startswith("access-control-")]
    if supplied:
        assert supplied not in r.text and all(supplied not in v for v in r.headers.values())


def test_gateway_token_missing_403(mcp_url, record):
    assert_gateway_forbidden(raw_post(mcp_url, initialize(), name="initialize", gateway_token=False))
    # Every method on the MCP path, including an allowed origin's preflight.
    assert_gateway_forbidden(raw_post(mcp_url, None, method="GET", name="GET", gateway_token=False))
    assert_gateway_forbidden(raw_post(mcp_url, None, method="OPTIONS", name="OPTIONS", gateway_token=False,
                                      headers={"Origin": ALLOWED_ORIGIN, "Access-Control-Request-Method": "POST"}))


def test_gateway_token_wrong_403(mcp_url, record):
    for supplied in (WRONG_SECRET, GATEWAY_SECRET + "x", GATEWAY_SECRET[:-1], ""):
        r = raw_post(mcp_url, initialize(), name="initialize", gateway_token=False,
                     headers={GATEWAY_TOKEN_HEADER: supplied})
        assert_gateway_forbidden(r, supplied or None)
    # Missing and wrong are indistinguishable.
    missing = raw_post(mcp_url, initialize(), name="initialize", gateway_token=False)
    wrong = raw_post(mcp_url, initialize(), name="initialize", gateway_token=False,
                     headers={GATEWAY_TOKEN_HEADER: WRONG_SECRET})
    assert (missing.status_code, missing.content) == (wrong.status_code, wrong.content)


def test_gateway_token_duplicate_403(mcp_url, record):
    headers = [("Accept", "application/json, text/event-stream"), ("Content-Type", "application/json"),
               (GATEWAY_TOKEN_HEADER, GATEWAY_SECRET), (GATEWAY_TOKEN_HEADER, GATEWAY_SECRET)]
    r = httpx.request("POST", mcp_url, content=json.dumps(initialize()).encode(), headers=headers, timeout=TIMEOUT)
    METRICS.add(Metric("raw", "initialize", 0.0, len(r.content)))
    assert_gateway_forbidden(r, GATEWAY_SECRET)


def test_gateway_token_correct_ok(mcp_url, record):
    r = raw_post(mcp_url, initialize(), name="initialize")
    assert r.status_code == 200
    assert r.json()["result"]["protocolVersion"] == VERSION
    r = raw_post(mcp_url, {"jsonrpc": "2.0", "id": 7, "method": "tools/call",
                           "params": {"name": "info", "arguments": {}}},
                 headers={"MCP-Protocol-Version": VERSION}, name="tools/call")
    assert r.status_code == 200 and r.json()["result"].get("isError") is not True


def test_gateway_token_not_needed_for_rest(base_url, record):
    r = httpx.get(base_url + "/api/v1/info", timeout=TIMEOUT)
    assert r.status_code == 200 and "dataVersion" in r.json()


# ---- gene-list version argument ----

def test_gene_list_version_path_traversal_is_tool_error(mcp_url, record):
    for tool in ("utils_cancerGeneList", "utils_allCuratedGenes"):
        for version in ("../RELEASE", "v4.25/..", "%2e%2e", "v4.25/../v4.24"):
            r = raw_post(mcp_url, {"jsonrpc": "2.0", "id": 8, "method": "tools/call",
                                   "params": {"name": tool, "arguments": {"version": version}}},
                         headers={"MCP-Protocol-Version": VERSION}, name="tools/call")
            assert r.status_code == 200
            result = r.json()["result"]
            assert result["isError"] is True
            assert result["content"][0]["text"].startswith("Invalid version '")


def test_gene_list_unknown_version_is_tool_error(mcp_url, record):
    # Well-formed but made up. The benchmark stack has no data repository token, so the release list
    # is unavailable and the version "could not be checked"; with a token it is "Unknown data release".
    for tool in ("utils_cancerGeneList", "utils_allCuratedGenes"):
        for version in ("v999.1", "v999.2", "999.3"):
            r = raw_post(mcp_url, {"jsonrpc": "2.0", "id": 9, "method": "tools/call",
                                   "params": {"name": tool, "arguments": {"version": version}}},
                         headers={"MCP-Protocol-Version": VERSION}, name="tools/call")
            assert r.status_code == 200
            result = r.json()["result"]
            assert result["isError"] is True
            text = result["content"][0]["text"]
            assert version in text
            assert "could not be checked" in text or text.startswith("Unknown data release")
