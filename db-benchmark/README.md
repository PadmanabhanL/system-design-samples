# db-benchmark

A learning PoC: run the same workloads against different database families on a single node, measure them
the same way, and explain each result in terms of the database's internals (B-tree vs LSM, WAL/fsync, MVCC,
consensus, in-memory hashing). The goal is a "which database for which use case" scorecard, not a leaderboard.

## Ground rules (what keeps the comparison fair)

- **One database at a time**, each in a container capped at **2 GB RAM (no swap) and 2 CPUs**.
- **Only memory settings are tuned**, because the defaults assume the database owns the whole machine. Everything else is stock.
- **The harness runs on the host JVM**, outside the container budget, so the client is not the bottleneck.
- **Native drivers only** in the measured path (JDBC, Lettuce, ...). Spring Boot is just the shell; no Spring Data/ORM.
- **Durability is always explicit** (`bench.durability`). Each database maps the three levels onto its own mechanism,
  and refuses a level it cannot provide rather than mislabelling the run:

  | DB         | `shipped` (as installed)                         | `relaxed` (ack before fsync)        | `strict` (fsync before ack)          |
  |------------|--------------------------------------------------|-------------------------------------|--------------------------------------|
  | Postgres   | `synchronous_commit=on` (= strict)               | `synchronous_commit=off`            | `synchronous_commit=on`              |
  | Redis      | RDB snapshots, AOF off                           | AOF `everysec`                      | AOF `always`                         |
  | MongoDB    | write concern majority (journaled)               | `w:1, j:false`                      | `majority, j:true`                   |
  | Cassandra  | commit log `periodic` 10 s (= relaxed)           | commit log `periodic`               | commit log `batch` (set at container start) |
  | CockroachDB| Raft log fsync per commit (= strict)             | not available (fails the run)       | same as shipped                      |
  | ClickHouse | async insert, ack after buffer flush, no fsync   | async insert, ack on receipt        | sync insert, one part per INSERT, fsync |
  | Memcached  | no persistence at all                            | (no effect)                         | (no effect)                          |
  | DynamoDB Local | n/a (emulator)                               | n/a                                 | n/a                                  |

- **Secondary indexes** (`bench.secondary-indexes` 0–3) are mapped to each database's own mechanism; the mapping is
  recorded in the `notes` column of every result row:

  | DB         | index 1 (user_id, ts)                    | index 2 (category)      | index 3 (amount)          |
  |------------|------------------------------------------|-------------------------|---------------------------|
  | Postgres / CockroachDB | B-tree index                 | B-tree index            | B-tree index              |
  | MongoDB    | compound index                           | index                   | index                     |
  | Redis      | sorted set per user (app-maintained)     | set per category        | global sorted set         |
  | Cassandra  | second table `records_by_user` (denormalised, 2x writes) | SAI index | SAI index            |
  | ClickHouse | the table's sort key `ORDER BY (user_id, ts)` | data-skipping `set` index | data-skipping `minmax` index |
  | DynamoDB   | GSI (userId, ts)                         | GSI (category)          | GSI (category, amount)    |
  | Memcached  | none possible (setting ignored)          |                         |                           |

- **Each run starts from a fresh, empty dataset**, after a warmup (which is then wiped).
- **Latency is reported as p50/p95/p99/p99.9/max** (HdrHistogram), plus a per-second time series to expose stalls.
- **Each written count is checked** against the stored count after the run.

## Running

```bash
scripts/run-all.sh                              # every database in sequence, same settings
DBS="postgres mongo" scripts/run-all.sh --bench.records=100000
scripts/bench.sh postgres                       # one database, full matrix: threads [1,8,32] x batch [1,100], 1M records
scripts/bench.sh redis --bench.durability=strict
scripts/bench.sh postgres --bench.records=100000 --bench.threads=1,8 --bench.secondary-indexes=3
```

`bench.sh` builds the jar, recreates the container from scratch, and runs the harness. Any `bench.*` property in
`src/main/resources/application.yml` can be overridden on the command line.

Output:
- `results/summary-<workload>.csv`: one row per run, appended across runs and databases.
- `results/timeseries/<run>.csv`: throughput and latency for every second of a run.

## Replication (3-node clusters)

`<db>-repl` profiles run the same database as a 3-node cluster with **the same per-node limits** (2 GB / 2 CPUs),
so the difference to the single-node numbers is the cost of replication. A cluster needs ~6 GB of Docker Desktop
memory; only one runs at a time.

`bench.replication-acks` (`leader`, `quorum`, `all`) says when a write is acknowledged, mapped per database:

| DB          | topology                         | `leader`                 | `quorum` (2 of 3)             | `all` (3 of 3)          |
|-------------|----------------------------------|--------------------------|-------------------------------|-------------------------|
| Postgres    | primary + 2 hot standbys (WAL streaming) | async (`synchronous_standby_names=''`) | `ANY 1 (replica1, replica2)` | `ANY 2 (replica1, replica2)` |
| MongoDB     | 3-member replica set (oplog)     | `w:1, j:true`            | `w:majority, j:true`          | `w:3, j:true`           |
| Cassandra   | 3 peers, RF=3, no leader         | CL `ONE`                 | CL `QUORUM`                   | CL `ALL`                |
| CockroachDB | 3 nodes, Raft per range          | not available            | Raft majority (the only mode) | not available           |
| Redis       | primary + 2 replicas (async)     | no `WAIT`                | `WAIT 1`                      | `WAIT 2`                |

Things to keep in mind when reading results:
- Postgres sync replication waits for the standby to **flush** WAL, not to **replay** it, so a synchronous standby
  can still serve a slightly stale read.
- Redis `WAIT` only confirms the replicas **received** the write (in memory). Redis replication is asynchronous;
  `WAIT` does not make it a consistent store.
- CockroachDB has no knob: every write is a Raft commit on a majority. That is also why its single-node numbers
  are already "replication-shaped".
- Cassandra has no leader: the coordinator sends every write to all replicas and only the number of acks it
  waits for changes.
- Only the first node of each cluster is reachable from the Mac (the others sit on container-internal IPs),
  so the client always talks to node 1; replication itself happens inside the Docker network.

Workloads:
- `ingest`: the usual write test at each ack level.
- `replica-lag`: a probe writes one record to the primary every 10 ms and polls a replica until it is
  readable; lag = visible on replica − acknowledged. Runs on an idle cluster (`threads=0`) and under
  background write load. Needs a directly readable replica: Postgres, MongoDB, Redis.

```bash
scripts/run-replicated.sh                      # baseline + cluster ingest + replica lag, all 5 databases
DBS="postgres redis" scripts/run-replicated.sh
```

## LSM vs B-tree write experiment

The folklore says LSM engines write faster than B-tree engines. Our first single-node results (Postgres beat
Cassandra) seem to contradict it, but they only tested a B-tree's best case: sequential keys, an index that fits in
RAM. This experiment tests the claim under the conditions where it should hold, and where it should not.

| Variable | Values | Why |
|---|---|---|
| Key order | sequential, random | Sequential appends to a B-tree's rightmost leaf (cheap). Random touches a random leaf: a random read-modify-write once the index outgrows memory. An LSM turns both into the same sequential append. |
| Data size | small (1M records, fits in 2 GB), large (20M, several times RAM) | The B-tree penalty only appears when pages must be fetched from disk. |
| Replication ack | none (single node), leader / quorum / all (3-node clusters) | Does replication change the picture? |

Held fixed: 100 B payload, zero secondary indexes, 8 threads, batch 100, matched durability (single node `relaxed`,
CockroachDB `shipped` since it cannot relax; clusters `shipped`). Every (db, size, key order) runs in a fresh container.

What is recorded in `results/lsm-vs-btree/summary-ingest-scale.csv`:

- `records_per_s`: overall throughput.
- `rate_first_10pct`, `rate_last_10pct`, `rate_ratio`: mean rate of the first vs last tenth of the seconds. A B-tree whose index
  outgrows RAM should slide (ratio well below 1); an LSM should stay flat. `n/a` for runs shorter than 10 s.
- `disk_written_mb`, `write_amp`: bytes the container wrote to disk (Docker block I/O) divided by bytes ingested
  (approximated as payload + 64 B), divided by node count. LSMs are expected to be *higher* here (compaction rewrites data):
  they trade write amplification for sequential I/O. `*_settled` re-reads the counter 10 s after the run to include the
  flush/compaction/checkpoint tail.

Hypotheses (each can be refuted by the numbers):

1. Sequential keys, small data: B-tree is as fast as LSM or faster.
2. Random keys, large data: B-tree throughput drops over the run and falls behind the LSM engines.
3. LSM write amplification is higher than the B-tree's.
4. Hash-partitioned stores (Cassandra, Redis, Memcached, DynamoDB) ignore key order, so they act as controls.

```bash
scripts/run-lsm-vs-btree.sh                                   # everything: hours; see the header of the script for knobs
DBS_ONLY="postgres cassandra" SIZES=small scripts/run-lsm-vs-btree.sh
SMALL_RECORDS=20000 LARGE_RECORDS=100000 scripts/run-lsm-vs-btree.sh   # smoke test the whole matrix
```

Limits: Docker Desktop's virtual disk is fast and fsync is cheap, which shrinks the random-I/O penalty a real disk would
impose. Each cell is a single run. `--bench.max-seconds` caps slow runs, which then report partial data (check `records_done`).
DynamoDB Local runs the small size only (about 200k records). Redis and Memcached are memory stores: at the large size they hit
their memory limit (errors or evictions), which is itself the result.

## Caveats

- **Docker Desktop on macOS** runs containers in a VM. Each request crosses host → VM networking, which puts a
  floor of roughly 0.1–0.2 ms on every round trip, and the VM's virtual disk makes `fsync` far cheaper than on
  real hardware. Single-record latencies therefore mostly measure the round trip; batched numbers show more of the engine.
- **Single node** (the default) makes distributed databases (Cassandra, CockroachDB) pay for their coordination without
  getting the scale-out benefit. Their results are single-node behaviour, not their ceiling.
- **DynamoDB Local** is used only to learn the API and its limits (25-item batch writes, unprocessed-item retries,
  400 KB items); its timings are not meaningful.
- **ClickHouse** is built for few, large inserts (thousands of rows each). Batches of 100 are still "small" for it;
  try `--bench.batch-sizes=10000` to see it at its intended use.
- **Cassandra** runs a 1 GB heap; with off-heap memory it sits close to the 2 GB container limit.
- **CockroachDB** runs with `ballast-size=0` (no 1 GB emergency-space file) so its data-dir size reflects actual data.

## Test plan

| #  | Test                                               | Status  |
|----|----------------------------------------------------|---------|
| 1  | Ingest 1M small records (single vs batched, 1–32 threads) | Done (all 8 databases) |
| 2  | Large values: 1 KB / 100 KB / 1 MB / 10 MB          | Phase 3 |
| 3  | Point reads                                        | Phase 3 |
| 4  | Range queries (user X between t1 and t2)           | Phase 3 |
| 5  | Concurrency sweep (1 → 64 threads)                 | Partly via `bench.threads` |
| 6  | Mixed read/write (95/5, 50/50)                     | Phase 3 |
| 7  | Updates and deletes (tombstones, MVCC bloat)       | Phase 3 |
| 8  | Secondary-index lookups                            | Phase 3 |
| 9  | Aggregations (count / sum / group by)              | Phase 3 |
| 10 | Disk and memory per 1M records                     | Collected on every run |
| 11 | Hot keys (Zipfian) vs uniform reads                | Phase 3 |
| 12 | Cold vs warm reads (after restart)                 | Phase 3 |
| 13 | Write contention on one row                        | Phase 3 |
| 14 | Multi-row transactions                             | Phase 3 |
| 15 | Index cost on writes (0 / 1 / 3 indexes)           | Supported via `bench.secondary-indexes` |
| 16 | Deep pagination (OFFSET vs cursor)                 | Phase 3 |
| 17 | Sustained load, p99 over time                      | Time series collected on every run |
| 18 | TTL / expiry                                       | Phase 3 |
| 19 | Crash durability (`docker kill` mid-ingest)        | Phase 3 |
| –  | Qualitative scorecard (consistency, flexibility, limits, ops effort) | Phase 4 |

| R1 | Write cost per replication ack level (3-node clusters) | Built |
| R2 | Replication lag, idle and under load               | Built (Postgres, MongoDB, Redis) |
| R3 | Failover: kill the primary mid-write, downtime and lost acked writes | Next |

Databases: Postgres, Redis, MongoDB, Cassandra, CockroachDB, Memcached, ClickHouse, DynamoDB Local.

## Layout

```
docker-compose.yml        one profile per database, identical limits
scripts/bench.sh          build, fresh container, run one database
scripts/run-all.sh        every database in sequence
scripts/run-replicated.sh single-node baseline, then 3-node cluster (ingest + replica lag)
docker/postgres/          primary init + standby entrypoint for streaming replication
docker/cassandra/         entrypoint that applies commit-log durability at start-up
src/main/java/com/dbbench
  adapter/                DbAdapter + Session interfaces, one package per database (jdbc/ = shared SQL base)
  data/DataGenerator      deterministic records: record(i) is identical on every run and every database
  engine/LoadDriver       closed-loop multi-threaded driver, HdrHistogram, 1-second sampler
  engine/DockerProbe      container memory and data-directory size
  workload/               workload definitions (ingest so far)
  report/ResultWriter     summary and time-series CSVs
```
