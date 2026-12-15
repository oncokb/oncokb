"""Clients used by the suite.

``SdkSession`` drives the official ``mcp`` Python SDK (Streamable HTTP client + ClientSession) from
synchronous pytest code: the session lives in its own event loop thread and requests are handed to
it one at a time. ``raw_post`` and ``rest_get`` are plain httpx calls for transport checks the SDK
abstracts away and for the REST side of parity.
"""
from __future__ import annotations

import asyncio
import concurrent.futures
import json
import os
import threading
import time
from dataclasses import dataclass, field
from typing import Any, Awaitable, Callable

import httpx
from mcp import ClientSession
from mcp.client.streamable_http import streamable_http_client

TIMEOUT = httpx.Timeout(60.0, read=120.0)

# Core requires the gateway shared secret on every MCP request (mcp.gateway_secret). The default
# is the throwaway value from docker-compose.yaml; MCP_BENCH_GATEWAY_SECRET overrides it.
GATEWAY_TOKEN_HEADER = "X-OncoKB-Gateway-Token"
GATEWAY_SECRET = os.environ.get("MCP_BENCH_GATEWAY_SECRET", "bench-only-fake-gateway-secret-do-not-use-0001")


def gateway_headers() -> dict[str, str]:
    return {GATEWAY_TOKEN_HEADER: GATEWAY_SECRET}


@dataclass
class Metric:
    kind: str  # mcp | rest | raw
    name: str  # MCP method or tool, REST path
    ms: float
    wire_bytes: int | None
    result_bytes: int | None = None
    case_id: str | None = None


@dataclass
class Metrics:
    items: list[Metric] = field(default_factory=list)
    lock: threading.Lock = field(default_factory=threading.Lock)

    def add(self, metric: Metric) -> None:
        with self.lock:
            self.items.append(metric)


METRICS = Metrics()


class SdkSession:
    def __init__(self, url: str, headers: dict[str, str] | None = None):
        self.url = url
        self.headers = {**gateway_headers(), **(headers or {})}
        self.init_result = None
        self.last_wire_bytes: int | None = None
        self._loop = asyncio.new_event_loop()
        self._thread = threading.Thread(target=self._loop.run_forever, name="mcp-sdk", daemon=True)
        self._queue: asyncio.Queue | None = None
        self._ready = concurrent.futures.Future()
        self._closed = concurrent.futures.Future()

    # -- lifecycle -------------------------------------------------------------------------
    def start(self, timeout: float = 120.0) -> "SdkSession":
        self._thread.start()
        asyncio.run_coroutine_threadsafe(self._main(), self._loop)
        start = time.perf_counter()
        self.init_result = self._ready.result(timeout=timeout)
        METRICS.add(Metric("mcp", "initialize", (time.perf_counter() - start) * 1000, self.last_wire_bytes))
        return self

    def close(self) -> None:
        if self._queue is not None:
            self._loop.call_soon_threadsafe(self._queue.put_nowait, None)
            try:
                self._closed.result(timeout=30)
            except Exception:
                pass
        self._loop.call_soon_threadsafe(self._loop.stop)
        self._thread.join(timeout=10)

    async def _on_response(self, response: httpx.Response) -> None:
        length = response.headers.get("content-length")
        self.last_wire_bytes = int(length) if length is not None else None

    async def _main(self) -> None:
        self._queue = asyncio.Queue()
        try:
            async with httpx.AsyncClient(
                headers=self.headers, timeout=TIMEOUT, event_hooks={"response": [self._on_response]}
            ) as http:
                async with streamable_http_client(self.url, http_client=http) as (read, write, _):
                    async with ClientSession(read, write) as session:
                        self._ready.set_result(await session.initialize())
                        while True:
                            item = await self._queue.get()
                            if item is None:
                                break
                            fn, future = item
                            try:
                                future.set_result(await fn(session))
                            except BaseException as e:  # noqa: BLE001 - handed back to the caller
                                future.set_exception(e)
        except BaseException as e:  # noqa: BLE001
            if not self._ready.done():
                self._ready.set_exception(e)
        finally:
            self._closed.set_result(None)

    # -- requests --------------------------------------------------------------------------
    def run(self, name: str, fn: Callable[[ClientSession], Awaitable[Any]], case_id: str | None = None,
            timeout: float = 120.0) -> Any:
        future: concurrent.futures.Future = concurrent.futures.Future()
        self.last_wire_bytes = None
        start = time.perf_counter()
        self._loop.call_soon_threadsafe(self._queue.put_nowait, (fn, future))
        result = future.result(timeout=timeout)
        elapsed = (time.perf_counter() - start) * 1000
        result_bytes = None
        if hasattr(result, "model_dump"):
            result_bytes = len(json.dumps(result.model_dump(by_alias=True, exclude_none=True, mode="json")).encode())
        METRICS.add(Metric("mcp", name, elapsed, self.last_wire_bytes, result_bytes, case_id))
        return result

    def call_tool(self, tool: str, args: dict[str, Any], case_id: str | None = None):
        return self.run(tool, lambda s: s.call_tool(tool, args), case_id)


def tool_payload(result) -> tuple[Any, bool, str]:
    """Returns (decoded payload, isError, text). Object payloads arrive in structuredContent; any
    other payload is one JSON text content item."""
    texts = [c.text for c in result.content if getattr(c, "type", None) == "text"]
    text = "\n".join(texts)
    if result.isError:
        return None, True, text
    if result.structuredContent is not None:
        return result.structuredContent, False, text
    try:
        return json.loads(text), False, text
    except ValueError:
        return text, False, text


def raw_post(url: str, body: bytes | str | dict | list | None, headers: dict[str, str] | None = None,
             method: str = "POST", name: str = "raw", gateway_token: bool = True) -> httpx.Response:
    """POSTs (or ``method``) to core. Sends the gateway secret unless ``gateway_token`` is False."""
    hdrs = {"Accept": "application/json, text/event-stream"}
    if gateway_token:
        hdrs.update(gateway_headers())
    if body is not None:
        hdrs["Content-Type"] = "application/json"
    hdrs.update(headers or {})
    if isinstance(body, (dict, list)):
        content = json.dumps(body).encode()
    elif isinstance(body, str):
        content = body.encode()
    else:
        content = body
    start = time.perf_counter()
    response = httpx.request(method, url, content=content, headers=hdrs, timeout=TIMEOUT)
    METRICS.add(Metric("raw", name, (time.perf_counter() - start) * 1000, len(response.content)))
    return response


def rest_get(base_url: str, path: str, params: dict[str, Any] | None, case_id: str | None = None) -> tuple[Any, httpx.Response]:
    start = time.perf_counter()
    response = httpx.get(base_url + path, params=params or {}, timeout=TIMEOUT, headers={"Accept": "application/json"})
    METRICS.add(Metric("rest", path, (time.perf_counter() - start) * 1000, len(response.content), None, case_id))
    response.raise_for_status()
    return response.json(), response
