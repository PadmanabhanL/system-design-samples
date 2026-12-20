#!/usr/bin/env bash
# Usage: scripts/bench.sh <db> [--bench.key=value ...]
# Builds the harness, stops every other benchmark container, starts a FRESH container (or cluster) for <db>,
# and runs the benchmark on the host JVM.
#   SKIP_BUILD=1  reuse the existing jar          REUSE=1  keep the running containers (no recreate)
set -euo pipefail
cd "$(dirname "$0")/.."

DB=${1:?usage: scripts/bench.sh <db|db-repl> [--bench.key=value ...]}
shift

# Some durability settings are container start-up config (Cassandra), so pass the requested level to compose.
export BENCH_DURABILITY
BENCH_DURABILITY=$(printf '%s\n' "$@" | sed -n 's/^--bench\.durability=//p' | tail -1)
BENCH_DURABILITY=${BENCH_DURABILITY:-shipped}

[[ -n "${SKIP_BUILD:-}" ]] || mvn -q -DskipTests package
JAR=$(ls target/db-benchmark-*.jar | grep -v original | head -1)

if [[ -z "${REUSE:-}" ]]; then
  echo ">> stopping all benchmark containers, recreating $DB"
  # shellcheck disable=SC2046
  docker compose $(docker compose config --profiles | sed 's/^/--profile /') down -v --remove-orphans >/dev/null 2>&1 || true
  # Clusters occasionally fail their first health check (a replica races the primary); retry from a clean slate.
  for attempt in 1 2 3; do
    docker compose --profile "$DB" up -d --wait && break
    [[ $attempt -lt 3 ]] || { echo "!! $DB did not become healthy after 3 attempts" >&2; exit 1; }
    echo ">> $DB unhealthy (attempt $attempt), recreating"
    docker compose --profile "$DB" down -v >/dev/null 2>&1
    sleep 5
  done
fi

java -Xms1g -Xmx1g --enable-native-access=ALL-UNNAMED --sun-misc-unsafe-memory-access=allow \
  -jar "$JAR" --bench.db="$DB" "$@"

echo ">> containers left running for inspection; stop with: docker compose --profile $DB down -v"
