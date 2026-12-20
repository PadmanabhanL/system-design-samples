#!/usr/bin/env bash
# Point-read experiment: how fast is a single-key read when the data fits in memory vs when it is several times larger?
#
# Per (db, size) a FRESH container: load N records (8 threads, batch 100), wait for background work to settle,
# warm up with a short read pass, then measure uniform random point reads at each thread level on that same data.
# Every read is verified (right record, found): a miss is an error, so an evicting cache cannot look fast.
# The interesting contrast is small (everything cached) vs large (a read must reach disk): B-tree page fetch vs
# LSM lookup through memtable + several SSTables with bloom filters.
#
# Defaults (override with env vars):
#   SINGLE="postgres mongo cassandra cockroach clickhouse redis memcached dynamodb"
#   SIZES="small large"  SMALL_RECORDS=1000000  LARGE_RECORDS=20000000  THREADS=1,8,32  READ_SECONDS=30
# Skipped on purpose: large for redis/memcached (memory stores cannot hold it), dynamodb (DynamoDB Local cannot),
# and cassandra (a single 2 GB node is OOM-killed by the load; see REPORT.md). DynamoDB small uses DYNAMO_RECORDS.
# Results: results/reads/summary-point-read.csv
cd "$(dirname "$0")/.."

SINGLE=${SINGLE:-"postgres mongo cassandra cockroach clickhouse redis memcached dynamodb"}
SIZES=${SIZES:-"small large"}
SMALL_RECORDS=${SMALL_RECORDS:-1000000}
LARGE_RECORDS=${LARGE_RECORDS:-20000000}
DYNAMO_RECORDS=${DYNAMO_RECORDS:-200000}
THREADS=${THREADS:-1,8,32}
READ_SECONDS=${READ_SECONDS:-30}
LOAD_SECONDS=${LOAD_SECONDS:-1500}      # cap on the load phase; an incomplete load aborts the cell (reads would hit missing data)
SETTLE=${SETTLE:-20}
PAYLOAD=${PAYLOAD:-100}
OUT=${OUT:-results/reads}

mvn -q -DskipTests package || exit 1

for size in $SIZES; do
  for db in $SINGLE; do
    if [[ $size == small ]]; then records=$SMALL_RECORDS; else
      case $db in
        redis|memcached|dynamodb|cassandra) echo "-- $db: large skipped (see header)"; continue ;;
      esac
      records=$LARGE_RECORDS
    fi
    [[ $db == dynamodb ]] && records=$DYNAMO_RECORDS
    durability=relaxed; [[ $db == cockroach ]] && durability=shipped

    echo "================ $db  size=$size ($records recs)  durability=$durability ================"
    SKIP_BUILD=1 scripts/bench.sh "$db" \
      --bench.workload=point-read --bench.records="$records" --bench.max-seconds="$LOAD_SECONDS" \
      --bench.threads="$THREADS" --bench.read-seconds="$READ_SECONDS" --bench.settle-seconds="$SETTLE" \
      --bench.payload-bytes="$PAYLOAD" --bench.secondary-indexes=0 --bench.durability="$durability" \
      --bench.replication-acks=none --bench.warmup-records=20000 --bench.results-dir="$OUT" \
      || echo "!! FAILED: $db size=$size"
    docker compose --profile "$db" down -v >/dev/null 2>&1
  done
done
echo ">> done. Results: $OUT/summary-point-read.csv"
