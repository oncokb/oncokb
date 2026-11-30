# OncoKB MCP end-to-end benchmark

Black-box checks of the core MCP endpoint (`/api/v1/mcp`) running in the enterprise WAR against
the public v7.1 demo dump (`api_test/mysql_dumps`: BRAF, ROS1, TP53). The tests use the official
Python `mcp` SDK (Streamable HTTP client, protocol `2025-11-25`), pytest and plain httpx. They
need no OncoKB token, LLM key or licensed data.

| Layer | Tests | What it covers |
| --- | --- | --- |
| A, protocol | `tests/test_protocol.py` | SDK initialize/initialized, ping, tools/list contract, resources list/read, prompts list/get, tool error vs JSON-RPC error |
| A, transport | `tests/test_transport.py` | Raw HTTP: JSON content type, 202 for notifications, 405 for GET/DELETE, version header/negotiation, Origin allowlist + CORS, 64 KiB body limit, batch/parse errors |
| A, gold | `tests/test_gold.py` + `cases/gold.yaml` | Field-level facts from the demo dump (calls, levels, regimens, Dx/Px, CNA/SV, lists, boundaries) |
| B, parity | `tests/test_parity.py` + `cases/parity.yaml` | MCP payload vs the REST body from the same server (protein, SV, CNA, list/metadata) |
| compact | `tests/test_compact.py`, `tests/test_paging_walk.py` + `cases/compact.yaml` | PR #4285 compact output and paging. Skipped while the server doesn't advertise those tool arguments |
| harness | `tests/test_harness.py` | Offline self-tests of the loader, the assertions and the parity diff |

Cases that resolve genomic/HGVS input through live Genome Nexus are in the `genome_nexus` group.
They run separately and are reported, but they don't gate.

## Run everything in Docker (what CI does)

```sh
./api_test/mcp/run.sh                 # mvn package -P enterprise, then boot, test and tear down
SKIP_BUILD=1 ./api_test/mcp/run.sh    # reuse web/target/app.war
MCP_BENCH_KEEP=1 ./api_test/mcp/run.sh  # leave the stack up afterwards
```

The Compose project is `oncokb-mcp-bench`. Core is published on host port `18089`
(`MCP_BENCH_CORE_PORT` overrides it), and MySQL isn't published. So the stack can run next to
`api_test/scripts` or a gateway stack. Reports go to `api_test/mcp/reports/{required,genome_nexus}/`.

## Run the tests from the host against a running stack

```sh
docker compose -f api_test/mcp/docker-compose.yaml up -d --build --wait mysql core
cd api_test/mcp
uv sync --frozen
uv run pytest -m "not genome_nexus"          # required suite
uv run pytest -m genome_nexus                # Genome Nexus group (needs internet)
uv run pytest tests/test_gold.py -k ros1     # a slice
MCP_BENCH_BASE_URL=http://host:port uv run pytest ...   # another core
docker compose -f ../../api_test/mcp/docker-compose.yaml --profile runner down -v --rmi local
```

The Origin tests expect core to allow `http://allowed.mcp-bench.test` (`-Dmcp.allowed_origins`, as
in the compose file). Set `MCP_BENCH_ALLOWED_ORIGIN` to match a different setup.

## Case files

`cases/*.yaml` are versioned (`schema_version: 1`) and loaded strictly by `bench/loader.py`. Loading
fails on unknown keys, duplicate ids, undeclared families, unknown assertion types and missing
assertion keys. Every case has an `id`, a `family` (declared in the file's `families`) and a
`tool`, and may also have:

- `args`, `tags`, `question` and `note`
- `source`: dump row references (A alteration, E evidence, C cancer type, T treatment, D drug)
- `group`: `required` or `genome_nexus`
- `requires_args`: tool arguments that must be advertised, otherwise the case is skipped
- `rest`: `{path, params}`, for parity cases
- `ignore`: dotted paths left out of parity

Assertion types: `equals`, `one_of`, `contains_text`, `matches`, `present`, `absent`, `is_null`,
`not_empty`, `length`, `includes`, `set_equals`, `any_match` / `none_match` (with `where` path=value
pairs and an exact `drugs` regimen set), and `tool_error`. A missing key, `null` and an empty
collection are three different things. Paths are dotted, `""` is the payload root, and a mapping is
compared by its keys in `includes`/`set_equals`.

Rules for gold values:

- Assert only the fields a question needs. Never commit response bodies.
- Every gold value must be checked against the live stack and the dump rows named in `source`.
- When demo data or core behavior changes a value on purpose, review and update the case in the
  same PR.

## Reports

Each run writes:

- `summary.json`: case-set SHA-256, demo dump hash, server data/app/OncoTree versions, totals and
  outcomes by case set/family and by group, wire/result bytes per call, and latency
  p50/p95/max per MCP method/tool and REST path
- `cases/*.json`: one file per test with its outcome, assertion paths and short failure messages
  (never whole bodies)
- `junit.xml`

The markdown summary is printed and also appended to `$GITHUB_STEP_SUMMARY` in Actions. Latency is
recorded as a trend and never gated. An empty selection exits non-zero.

## Known server issues the suite pins

- `test_transport.py::test_allowed_origin_single_cors_header` is a strict xfail. The wildcard
  Tomcat `CorsFilter` in `web-enterprise.xml` still adds `Access-Control-Allow-Origin: *` after
  `McpOriginFilter` set the allowed origin, so the response carries two values and browsers reject
  it. When it's fixed the test will XPASS, which fails the run. Remove the marker then.
- In demo data, named fusions (`EZR-ROS1 Fusion`) don't match current queries (`EZR::ROS1 Fusion`),
  so they fall back to the gene's `Fusions` call. The gold cases assert only class-level fusion
  behavior.
