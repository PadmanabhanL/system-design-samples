#!/usr/bin/env bash
# Usage: scripts/run-all.sh [--bench.key=value ...]
# Runs every single-node database in sequence with identical settings; results accumulate in results/.
# Pick a subset with:  DBS="postgres mongo" scripts/run-all.sh
cd "$(dirname "$0")/.."
DBS=${DBS:-"postgres redis mongo cassandra cockroach memcached clickhouse dynamodb"}

mvn -q -DskipTests package || exit 1
for db in $DBS; do
  echo "================================ $db ================================"
  SKIP_BUILD=1 scripts/bench.sh "$db" "$@" || echo "!! $db failed, continuing with the next database"
  docker compose --profile "$db" down -v >/dev/null 2>&1
done
