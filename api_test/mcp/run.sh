#!/usr/bin/env bash
# Boots MySQL (v7.1 demo dump) + core (enterprise WAR, MCP enabled) under the oncokb-mcp-bench
# Compose project, runs the MCP benchmark (layers A + B) in a container on the Compose network, and
# always tears the stack down.
#
#   ./api_test/mcp/run.sh              # build the WAR, then run
#   SKIP_BUILD=1 ./api_test/mcp/run.sh # reuse web/target/app.war + webapp-runner.jar
#   MCP_BENCH_KEEP=1 ...               # leave the stack running afterwards
#
# Exit status: the required suite's (everything except the genome_nexus group). The genome_nexus
# group (live Genome Nexus) runs afterwards and is reported, but never fails the run.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"
COMPOSE=(docker compose -f api_test/mcp/docker-compose.yaml)
REPORTS="$ROOT/api_test/mcp/reports"

teardown() {
  "${COMPOSE[@]}" logs --no-color core > "$REPORTS/core.log" 2>&1 || true
  if [ "${MCP_BENCH_KEEP:-0}" != "1" ]; then
    "${COMPOSE[@]}" --profile runner down -v --remove-orphans --rmi local || true
  fi
}

if [ "${SKIP_BUILD:-0}" != "1" ]; then
  mvn -ntp package -P enterprise -DskipTests=true
fi
for f in web/target/app.war web/target/dependency/webapp-runner.jar; do
  [ -f "$f" ] || { echo "missing $f; build with: mvn -ntp package -P enterprise -DskipTests=true" >&2; exit 2; }
done

rm -rf "$REPORTS"
mkdir -p "$REPORTS"
trap teardown EXIT

"${COMPOSE[@]}" up -d --build --wait --wait-timeout 600 mysql core
"${COMPOSE[@]}" --profile runner build mcp-bench

set +e
"${COMPOSE[@]}" --profile runner run --rm -e MCP_BENCH_REPORT_DIR=/reports/required mcp-bench \
  -m "not genome_nexus" --junitxml=/reports/required/junit.xml
required=$?
"${COMPOSE[@]}" --profile runner run --rm -e MCP_BENCH_REPORT_DIR=/reports/genome_nexus mcp-bench \
  -m genome_nexus --junitxml=/reports/genome_nexus/junit.xml
genome_nexus=$?
set -e

echo "required suite exit status: $required (0 = pass, 5 = nothing collected)"
echo "genome_nexus group exit status: $genome_nexus (reported only, not gated)"
exit "$required"
