# OncoKB MCP end-to-end benchmark

Black-box checks of the core MCP endpoint (`/api/v1/mcp`) running in the enterprise WAR against
the public v7.1 demo dump (`api_test/mysql_dumps`: BRAF, ROS1, TP53). The tests use the official
Python `mcp` SDK (Streamable HTTP client, protocol `2025-11-25`), pytest and plain httpx. They
need no OncoKB token, LLM key or licensed data.

| Layer | Tests | What it covers |
| --- | --- | --- |
| A, protocol | `tests/test_protocol.py` | SDK initialize/initialized, ping, tools/list contract, `get_guide` vs the guide resources, strict string arguments, text-only summaries, resources list/read, prompts list/get, tool error vs JSON-RPC error |
| A, transport | `tests/test_transport.py` | Raw HTTP: JSON content type, 202 for notifications, 405 for GET/DELETE, version header/negotiation, Origin allowlist + CORS, 64 KiB body limit, batch/parse errors, gateway secret (missing/wrong/duplicate 403, correct OK), gene-list version validation (malformed and unknown releases) |
| A, gold | `tests/test_gold.py` + `cases/gold.yaml` | Field-level facts from the demo dump (calls, levels, regimens, Dx/Px, CNA/SV, lists, boundaries) |
| B, parity | `tests/test_parity.py` + `cases/parity.yaml` | MCP `detail=full` (and every page of a gene list) vs the REST body from the same server (protein, SV, CNA, list/metadata), plus a check that each compact default is a faithful summary of the same REST answer |
| compact | `tests/test_compact.py`, `tests/test_paging_walk.py` + `cases/compact.yaml` | Compact annotation output, gene-list paging (walk through cap-cut pages) and the 32 KB result cap |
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

Core requires the gateway shared secret on every MCP request: the compose file starts it with a
throwaway `-Dmcp.gateway_secret`, and every benchmark request sends the same value in
`X-OncoKB-Gateway-Token` (`bench/client.py`). Set `MCP_BENCH_GATEWAY_SECRET` when testing a core
started with a different secret.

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
- `rest`: `{path, params}`, for parity cases
- `ignore`: dotted paths left out of parity (`[]` means every list item)
- `mcp_omits`: for gene-list parity, item fields MCP deliberately leaves out, mapped to the exact
  value REST must hold (e.g. `{summary: "", background: ""}` with `includeEvidence: false`). Every
  MCP item must lack them and every REST item must hold that value before they are dropped

Assertion types: `equals`, `one_of`, `contains_text`, `matches`, `present`, `absent`, `is_null`,
`not_empty`, `length`, `includes`, `set_equals`, `any_match` / `none_match` (with `where` path=value
pairs and an exact `drugs` regimen set), and `tool_error`. A missing key, `null` and an empty
collection are three different things. Paths are dotted, `""` is the payload root, and a mapping is
compared by its keys in `includes`/`set_equals`.

Every argument a case passes must be advertised by the tool in `tools/list`; otherwise the case
fails (it is never skipped).

## What MCP adds on top of REST (PR #4285)

- Annotation tools return a compact summary by default (`detail: compact`, `mutationEffect` as the
  known-effect string, null fields left out, the 5 most important treatments plus counts).
  `detail: full` returns the REST body with `detail: "full"` added.
- Gene-list tools return paged objects (`total`, `offset`, `limit`, `returned`, `hasMore`,
  `nextOffset`, `genes`), each gene with a `genePage` link; `utils_allCuratedGenes` defaults
  `includeEvidence` to false (REST: true) and then leaves `summary`/`background` out.
- Every data result has a `provenance` object (data version, citation, disclaimer, oncokb.org links).
- `get_guide` is the only tool with no REST endpoint. It returns a guide resource's Markdown as text
  content, with no `structuredContent`.
- String arguments must be JSON strings, and `null` means the argument was not given.
- A gene-list `version` must be an existing data release; REST answers with the HTTP status instead.
- Results are capped at 32 KB (`mcp.max_result_bytes`). A cut answer carries `truncation` with the
  JSON pointer, original and returned size of every cut, and counts are recomputed after the cut.

Gold cases that need regimens or Dx/Px rows ask for `detail: full` and assert `truncation` is absent,
so a cap cut shows up as such. Parity takes exactly those MCP-only fields off (`bench/parity.py`):

- Each cut is keyed by a valid RFC 6901 pointer: a leading `/`, only `~0`/`~1` escapes, array
  indices in canonical non-negative decimal and in range. Its record must hold non-negative integer
  counts with returned <= original, and the original size must match REST. A string's size is in
  UTF-16 code units, as Java's `String.length()` counts it, and a string cut never ends inside a
  surrogate pair (`McpText.prefix`). What MCP kept must be the REST prefix in order.
- Every page of a gene-list walk is checked:
  - the envelope: offset, limit, returned, total, totalUnfiltered, and `evidenceIncluded` equal to
    the request
  - `hasMore` is a boolean, false only on the last page, which has no `nextOffset`
  - the exact `genePage` link on each gene that gets one, and no `genePage` key at all (not even
    null) on any other gene
  - its genes equal in order to the REST window at that offset, and any cut of that window

  Only then is the assembled list compared with REST.
- The compact check mirrors core's compaction rules. Text values are trimmed with Java's
  `String.trim()`, and a field empty in REST must be absent from the compact answer.
  `genomicIndicators` lists the trimmed names when REST's array is non-empty (an empty list if
  every name is blank) and is absent otherwise. A non-empty REST `errors` list must be in the compact
  answer unchanged; an empty one is left out. The demo stack has no transcript service, so it reports
  no error for BRAF A600E (reference mismatch); an ambiguous fusion name gives a real error instead,
  and the unit tests cover the mismatch. Only the text content replaces control and format characters
  in caller text; `errors` messages stay strictly equal to REST. For `treatmentLimit` covering every treatment and
  an uncut answer, the treatments must be exactly the REST treatments (as a multiset), with
  consistent counts.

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

## Known server and data issues

- In demo data, named fusions (`EZR-ROS1 Fusion`) don't match current queries (`EZR::ROS1 Fusion`),
  so they fall back to the gene's `Fusions` call. The gold cases assert only class-level fusion
  behavior.
- `test_transport.py::test_allowed_origin_single_cors_header` guards the duplicate
  `Access-Control-Allow-Origin` bug fixed in #4283 (the wildcard Tomcat `CorsFilter` used to add
  `*` after `McpOriginFilter` set the allowed origin).
- A full BRAF V600E answer without a tumor type (~59 KB, 30 treatments) is cut to its first
  treatments by the 32 KB cap. That is the documented cap behavior, reported in `truncation`
  (`compact.cap.full-detail-reports-treatment-cut`); pass a tumor type or use the compact default.
