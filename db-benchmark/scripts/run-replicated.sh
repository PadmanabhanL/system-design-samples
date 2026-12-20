#!/usr/bin/env bash
# Replication benchmarks. For each database:
#   1. single-node baseline with the same settings (ack=none)
#   2. 3-node cluster, ingest at every ack level (leader / quorum / all)
#   3. 3-node cluster, replication lag on an idle cluster and under write load (DBs with a readable replica)
# Results go to results/replication/. Extra --bench.* args apply to every step.
#   DBS="postgres mongo" scripts/run-replicated.sh
cd "$(dirname "$0")/.."
DBS=${DBS:-"postgres mongo redis cockroach cassandra"}
OUT=--bench.results-dir=results/replication
INGEST="--bench.workload=ingest --bench.records=${RECORDS:-200000} --bench.threads=8,32 --bench.batch-sizes=1,100"
LAG="--bench.workload=replica-lag --bench.records=2000000 --bench.threads=0,8 --bench.batch-sizes=100 --bench.max-seconds=30"

mvn -q -DskipTests package || exit 1
for db in $DBS; do
  echo "================================ $db (single-node baseline) ================================"
  SKIP_BUILD=1 scripts/bench.sh "$db" $INGEST $OUT "$@" || echo "!! $db baseline failed"

  echo "================================ $db-repl: ingest ================================"
  SKIP_BUILD=1 scripts/bench.sh "$db-repl" $INGEST --bench.replication-acks=leader,quorum,all $OUT "$@" \
    || echo "!! $db-repl ingest failed"

  echo "================================ $db-repl: replica lag ================================"
  SKIP_BUILD=1 REUSE=1 scripts/bench.sh "$db-repl" $LAG --bench.replication-acks=leader,quorum,all $OUT "$@" \
    || echo "!! $db-repl replica-lag failed"

  docker compose --profile "$db-repl" down -v >/dev/null 2>&1
done
