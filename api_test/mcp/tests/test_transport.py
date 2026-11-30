"""Layer A, transport: Streamable HTTP semantics the SDK hides, checked with raw HTTP."""
from __future__ import annotations

import json
import os

import pytest

from bench.client import raw_post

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


@pytest.mark.xfail(strict=True, reason=(
    "Server bug: the wildcard Tomcat CorsFilter mapped after McpOriginFilter (web-enterprise.xml) still "
    "adds 'Access-Control-Allow-Origin: *' to MCP responses, so an allowed browser origin gets two "
    "values and the browser rejects the response. Flip to a normal test once fixed."))
def test_allowed_origin_single_cors_header(mcp_url, record):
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
