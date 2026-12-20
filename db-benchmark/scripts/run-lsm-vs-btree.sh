#!/usr/bin/env bash
# LSM vs B-tree write experiment: does an LSM engine really out-write a B-tree, and when?
#
# Varies two things, everything else held fixed (payload, threads, batch, zero secondary indexes, durability):
#   key order  sequential (B-tree best case: always append to the rightmost leaf) vs random (touch a random leaf)
#   data size  SMALL (index and data fit in the 2 GB container) vs LARGE (several times larger than RAM)
# and records, per run: rec/s, throughput of the first vs last 10% of seconds (does it slow down as data grows?),
# disk bytes written / bytes ingested (write amplification), peak memory, final on-disk size.
#
# Each (db, size, key order) gets a FRESH container so one run's leftovers cannot skew the next.
# Within one container the replication acks run one after another, wiping the table in between.
#
# Defaults (override with env vars):
#   SINGLE="postgres mongo cassandra cockroach clickhouse redis memcached dynamodb"
#   CLUSTERS="postgres-repl mongo-repl cassandra-repl cockroach-repl redis-repl"   (set CLUSTERS="" to skip)
#   SMALL_RECORDS=1000000  LARGE_RECORDS=20000000  SIZES="small large"  ORDERS="sequential random"
#   SMALL_SECONDS=300 LARGE_SECONDS=600 CLUSTER_LARGE_SECONDS=300     per-run time cap (slow DBs report partial data)
#   THREADS=8 BATCH=100 (BATCH_<db> overrides, e.g. BATCH_clickhouse=1000) PAYLOAD=100 ACKS="leader,quorum,all"
# Durability is matched where possible: single node = relaxed (CockroachDB cannot relax -> shipped); clusters = shipped.
# Examples:
#   DBS_ONLY="postgres cassandra" SIZES=small scripts/run-lsm-vs-btree.sh      quick look
#   SMALL_RECORDS=20000 LARGE_RECORDS=100000 scripts/run-lsm-vs-btree.sh        smoke test of the whole matrix
cd "$(dirname "$0")/.."

SINGLE=${SINGLE:-"postgres mongo cassandra cockroach clickhouse redis memcached dynamodb"}
CLUSTERS=${CLUSTERS-"postgres-repl mongo-repl cassandra-repl cockroach-repl redis-repl"}
SIZES=${SIZES:-"small large"}
ORDERS=${ORDERS:-"sequential random"}
SMALL_RECORDS=${SMALL_RECORDS:-1000000}
LARGE_RECORDS=${LARGE_RECORDS:-20000000}
SMALL_SECONDS=${SMALL_SECONDS:-300}
LARGE_SECONDS=${LARGE_SECONDS:-600}
CLUSTER_LARGE_SECONDS=${CLUSTER_LARGE_SECONDS:-300}
THREADS=${THREADS:-8}
BATCH=${BATCH:-100}
PAYLOAD=${PAYLOAD:-100}
ACKS=${ACKS:-"leader,quorum,all"}
DYNAMO_RECORDS=${DYNAMO_RECORDS:-200000}   # DynamoDB Local returns HTTP 500 beyond roughly 290k items (1 GB heap)
OUT=${OUT:-results/lsm-vs-btree}
DBS_ONLY=${DBS_ONLY:-}

mvn -q -DskipTests package || exit 1

run() { # db size order
  local db=$1 size=$2 order=$3 base=${1%-repl} records seconds durability acks batch_var batch
  if [[ $size == small ]]; then records=$SMALL_RECORDS; seconds=$SMALL_SECONDS
  else records=$LARGE_RECORDS; seconds=$LARGE_SECONDS; [[ $db == *-repl ]] && seconds=$CLUSTER_LARGE_SECONDS; fi
  if [[ $base == dynamodb ]]; then
    [[ $size == large ]] && { echo "-- $db: large skipped (DynamoDB Local cannot hold it)"; return; }
    records=$DYNAMO_RECORDS
  fi
  if [[ $db == *-repl ]]; then durability=shipped; acks=$ACKS; else durability=relaxed; acks=none; fi
  [[ $base == cockroach ]] && durability=shipped
  batch_var=BATCH_$base; batch=${!batch_var:-$BATCH}

  echo "================ $db  size=$size ($records recs)  order=$order  durability=$durability  acks=$acks ================"
  SKIP_BUILD=1 scripts/bench.sh "$db" \
    --bench.workload=ingest-scale --bench.key-orders="$order" \
    --bench.records="$records" --bench.max-seconds="$seconds" \
    --bench.threads="$THREADS" --bench.batch-sizes="$batch" --bench.payload-bytes="$PAYLOAD" \
    --bench.secondary-indexes=0 --bench.durability="$durability" --bench.replication-acks="$acks" \
    --bench.warmup-records=20000 --bench.results-dir="$OUT" \
    || echo "!! FAILED: $db size=$size order=$order"
  docker compose --profile "$db" down -v >/dev/null 2>&1
}

for size in $SIZES; do
  for db in $SINGLE $CLUSTERS; do
    [[ -z $DBS_ONLY || " $DBS_ONLY " == *" ${db%-repl} "* ]] || continue
    for order in $ORDERS; do
      run "$db" "$size" "$order"
    done
  done
done
echo ">> done. Results: $OUT/summary-ingest-scale.csv  (per-second series in $OUT/timeseries/)"
