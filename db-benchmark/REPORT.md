# db-benchmark report

What we measured, what it shows, and what it does not show. Everything here comes from one MacBook running Docker Desktop,
one run per cell, and a harness written to teach internals, not to rank products. Raw numbers live in `results/`
(gitignored); charts in `results/charts/`.

## 1. Conditions (read before quoting any number)

| | |
|---|---|
| Harness | Java 25, Spring Boot as a shell only, native drivers in the measured path (no ORM) |
| Resources | each DB container capped at 2 GB RAM (no swap) and 2 CPUs; one DB running at a time; harness on the host JVM |
| Topology | single node first; 3-node clusters for replication (Postgres, MongoDB, Redis, Cassandra, CockroachDB) |
| Disk | Docker Desktop virtual disk on an SSD: `fsync` is cheap and random I/O is cheap, which **understates** B-tree random-write penalties |
| Repeats | **one run per cell, except the LSM-vs-B-tree write matrix for Postgres, MongoDB, CockroachDB and ClickHouse (single node), which is the median of 3 runs.** Those 3 runs differed by only 1.01-1.14x (max/min); earlier single runs elsewhere showed outliers up to 3x, so treat differences under ~1.5x in single-run cells as noise |
| Durability | not matched in the first ingest tier (each DB "as shipped"). The LSM experiment matches it: single node `relaxed` (CockroachDB `shipped`, it cannot relax), clusters `shipped` |

## 2. Single-node ingest, 1M records, as-shipped settings

(From the first full run: 200 B records, one secondary index, 8 threads unless stated.)

- **Batching helps every database**, by very different amounts (100 records per request vs 1, 8 threads):
  Cassandra ×4.9, CockroachDB ×7.2, Redis ×10, Postgres ×12, Memcached ×19, MongoDB ×20, ClickHouse ×100.
  Round trips, not storage engines, dominate single-record writes on this setup.
- **At 100 per request, 8 threads:** Memcached 599K rec/s, Redis 267K, Postgres 212K, MongoDB 161K, CockroachDB 75K,
  Cassandra 26K, ClickHouse 4.4K.
- **More threads is not always better.** Past 8 threads with batching, Postgres lost 33%, Cassandra 28%, MongoDB 14%;
  Redis gained 27% and ClickHouse 279%. p99 rises with threads everywhere except ClickHouse (Cassandra reached 1.3 s at 32 threads).
- **Memory:** Cassandra peaked at 2,045 MB and CockroachDB at 1,992 MB of the 2,048 MB limit.

**What this does not mean:** "Postgres writes faster than Cassandra." That run used sequential keys, a data set that fits in RAM,
a single node and a durability setting that differs per database (section 1). It tested a B-tree's best case. Section 3 tests the rest.

## 3. LSM vs B-tree: key order x data size

Question: engines built on LSM trees are said to write faster than B-trees. When is that true?

Design: key order (sequential vs random) x data size (1M records vs 20M, the latter several times the container's RAM),
100 B payload, no secondary indexes, 8 threads, batch 100, matched durability, a fresh container per cell.
Metrics: records/s, first-vs-last-tenth throughput, and disk bytes written per byte ingested (Docker block I/O; "write amp").

### Results, large data (20M records), single node

| DB (engine) | rec/s sequential | rec/s random | random as % of sequential | write amp seq → random |
|---|---|---|---|---|
| MongoDB (B-tree) | 393K | 30K * | **8%** | 3.0 → **38** |
| CockroachDB (LSM) | 136K | 24K * | **18%** | 3.7 → **17** |
| Postgres (B-tree) | 289K | 175K | **61%** | 7.2 → **17** |
| ClickHouse (merge-tree) | 255K | 236K | 93% | 2.3 → 2.3 |
| Redis (hash, in-RAM) | 491K | 476K | 97% | memory limit hit at ~3.8M records |
| Memcached (hash, in-RAM) | 346K | 344K | 99% | evicted 66% of records |
| Cassandra (LSM) | OOM-killed | 38K (8M records) | n/a | n/a / 5.9 |

\* stopped by the 600 s cap; rate is over the partial run (MongoDB 17.8M and CockroachDB 14.5M records written).

Small data (1M records): Postgres 106% (no penalty), ClickHouse 101%, Cassandra 110%, Redis 99%, DynamoDB Local 99%;
but MongoDB already 44% and CockroachDB 54%.

The four engines above (Postgres, MongoDB, CockroachDB, ClickHouse) are the median of 3 runs, with run-to-run spread of 1.01-1.14x; Cassandra, Redis, Memcached and DynamoDB are single runs.

### What we can say

1. **Random keys hurt, and only once the data outgrows memory** (for Postgres). With sequential keys and a small index Postgres is
   as fast as anything here, which explains the earlier "Postgres beats Cassandra" result. Charts: `06`, `08`.
2. **Write amplification rises with random keys on three of four engines** (2-12x). Chart `07`.
3. **"LSM" alone is not the explanation.** CockroachDB is LSM-based and lost 82%; ClickHouse (batch, sort, merge) lost 7%.
   CockroachDB also pays for Raft replication machinery, MVCC and range splits on a 2 GB node; we did not isolate which part dominates.
4. **Hash-partitioned stores are indifferent to key order** (Cassandra on small data, Redis, Memcached, DynamoDB Local), as designed.
   They are controls, not evidence for or against LSM.
5. **The folklore as usually stated ("LSM writes faster than B-tree") was not confirmed head to head here.** The only clean
   LSM data point at scale, Cassandra, was not comparable: it did 27-38K rec/s against Postgres's 175-290K in every run it
   survived, and it could not hold sustained ingest inside 2 GB (see below).

### What we cannot say

- **Cassandra could not be tested at scale.** It was OOM-killed (`OOMKilled=true`, exit 137) in four of five large attempts,
  at 2.8M-16M records, with a 1 GB heap plus off-heap memtables in a 2 GB container. The one completed run (random, 8M) peaked at 2,047 MB.
  That is a statement about Cassandra *in this container*, not about Cassandra.
- **Redis and Memcached are memory stores**; their large-data numbers describe their memory policy (Redis refuses writes, Memcached evicts), not disk behaviour.
- **CockroachDB and MongoDB random runs hit the 600 s cap.** Rates are partial-run averages. First-vs-last-tenth throughput is only meaningful for runs of 10 s or more; most small runs are shorter.
- **Repetition is partial.** The four main engines have 3 runs per cell (tight spread); Cassandra, Redis, Memcached, DynamoDB Local and everything in sections 3b and 4 are single runs.
- **Write amplification is approximate.** "Bytes ingested" is payload + 64 B per record; ratios between databases hold, absolute values are indicative.
- **Fast disk.** A real disk, where random 4 KB reads and writes are expensive, would very likely widen the gaps.
- **MyRocks vs InnoDB** (same SQL layer, B-tree vs LSM engine) would isolate the engine effect more cleanly than comparing products. Not run.

## 3b. Point reads: small (cached) vs large (several times RAM)

Single-key reads of uniformly random existing records, each verified (found, right record; a miss is an error).
Load N records (8 threads, batch 100), settle 20 s, warm up, then measure 30 s per thread level on the same data.
No secondary indexes, `relaxed` durability (CockroachDB `shipped`). Raw rows: `results/reads/summary-point-read.csv`.

| DB | 1M records, reads/s at 1 / 8 / 32 threads | 20M records, reads/s at 1 / 8 / 32 threads | p99 ms at 8 threads, 1M / 20M |
|---|---|---|---|
| Postgres | 7.6K / 33K / 46K | 4.8K / 16.6K / 19.5K | 0.39 / 1.35 |
| MongoDB | 7.2K / 30K / 33K | 3.5K / 16.8K / 12.4K | 0.45 / 0.91 |
| CockroachDB | 4.9K / 20K / 26K | 3.6K / 12.0K / 12.4K | 1.24 / 1.85 |
| ClickHouse | 448 / 459 / 399 | 381 / 346 / 272 | 86 / 89 |
| Redis | 7.3K / 28K / 36K | not run (memory store) | 0.64 / n/a |
| Memcached | 7.4K / 31K / 48K | not run (memory store) | 0.46 / n/a |
| DynamoDB Local | 2.7K / 11.5K / 11K (200k records) | not run | 2.2 / n/a |
| Cassandra | **no result** | not run | n/a |

### What we can say

1. **When the data is cached, single-key reads measure the network, not the engine.** Postgres, MongoDB, Redis and Memcached
   are within ~10% of each other at 1 and 8 threads (p50 0.13 ms alone, 0.25 ms at 8 threads): the Docker round trip dominates.
2. **Larger-than-RAM data cut point-read throughput by 40-50%** for Postgres, MongoDB and CockroachDB at 8 threads (an extra disk fetch per read),
   and made tails far worse: Postgres's slowest read went from ~3 ms to 779 ms.
3. **ClickHouse is not a point-read engine** (~350-450 reads/s, p50 2-5 ms, p99 up to 280 ms): its sparse index forces a read and decompress of a whole granule
   (8,192 rows) per key. That is its design, not a defect; it is built for scans.
4. **Beyond ~8 threads, more concurrency stops paying** on 2 CPUs: MongoDB at 20M records got slower going from 8 to 32 threads (16.8K to 12.4K).

### What we cannot say

- **Cassandra: no read numbers.** A single 2 GB node could not be loaded with 1M records reliably by this harness: three separate attempts failed
  (write timeouts at 8 and 4 threads, then a lost connection, with the node probably killed for memory), though the same 1M-record load had completed in the write
  matrix. It is running at its memory ceiling and fails unpredictably. Reads on a 3-node Cassandra cluster, or on a single node with 4 GB, would be the way to test it.
- Uniform random keys only. No hot keys / skew, no cold-start measurement (the read warm-up deliberately removes it), no multi-key reads.
- Single-key reads cannot separate engines while data is cached; multi-key reads (`IN` / pipelined) or range scans would.
- One run per cell, and Redis/Memcached/DynamoDB were not tested at large sizes.
- ClickHouse's first large load lost ~5,000 records to its memory limit; the harness now wipes and retries a failed load with fewer threads, and the reported ClickHouse large numbers are from a clean second run.

## 4. Replication (3-node clusters)

Same matrix as section 3 (key order x data size), on 3-node clusters, with the acknowledgement level varied:
**leader** (primary only), **quorum** (a majority of replicas), **all**. Durability `shipped`, 100 B payload, 8 threads, batch 100.
CockroachDB only offers quorum (Raft). Chart `09-replication-ack-cost.png`; raw rows have `nodes=3`.

### Results, large data (20M records or the 300 s cap), records/s

| Cluster | Keys | leader | quorum | all |
|---|---|---|---|---|
| Postgres | sequential | 248K | 181K | 136K |
| Postgres | random | 55K * | 45K * | 52K * |
| MongoDB | sequential | 165K | 145K | 87K |
| MongoDB | random | 29K * | 27K * | 25K * |
| Cassandra | sequential | 44K * | 33K * | 31K * |
| Cassandra | random | 43K * | 33K * | 31K * |
| CockroachDB | sequential | n/a | 107K | n/a |
| CockroachDB | random | n/a | 33K * | n/a |
| Redis (memory-limited) | sequential | 448K | 372K | 355K |
| Redis (memory-limited) | random | 515K | 417K | 407K |

\* stopped by the 300 s cap before 20M records; rate is over the partial run. Redis stopped near 3.5M records at its memory limit.

### What we can say

1. **Strict acks cost throughput, and the cost grows with load.** On sequential keys at large data: Postgres -27% (quorum) and -45% (all);
   MongoDB -12% and -47%; Cassandra -25% and -29%; Redis -17% and -21%. On small data the Postgres cost was invisible
   (263K / 280K / 282K), because a batch of 100 amortises the extra standby round trip over many rows; it appears once the
   primary is busy with larger-than-memory work.
2. **Key order still dominates replication.** Random keys cost Postgres 78% and MongoDB 82% at leader ack (single node: 39% and 92%).
   CockroachDB lost 69% (107K to 33K). The ack level is a smaller effect than key order once data outgrows RAM.
3. **Cassandra ignores key order, again** (44K vs 43K at leader), consistent with hash partitioning. Unlike the 2 GB single node it
   survived 20M-record loads here (three nodes, 6 GB in total; memory peaked near 6 GB), with only a handful of write timeouts.
4. **The Postgres random-key numbers do not order by ack level** (55K, 45K, 52K); that is noise around a slow, capped load, so do not read an ack effect from them.

### What we cannot say

- Replica lag (how stale a reader is) was measured only in the earlier smoke runs, not in this matrix.
- No node was ever failed, so these numbers say nothing about availability or failover.
- All nodes share one Docker VM and one SSD, so replication traffic never crosses a real network and "all replicas" is cheaper than it would be in production.
- One run per bar; differences below ~1.5x are within the earlier observed run-to-run spread.

### Harness issues found along the way

- **Postgres replicas could fail to start.** The replica entrypoint used `pg_basebackup -C`; a failed first attempt left the replication slot behind,
  and every retry died on "slot already exists". It now drops a stale slot before retrying. This cost several cells their first attempt
  (Postgres cluster results come from reruns).
- `scripts/bench.sh` now retries cluster startup up to three times.

## 5. Preliminary guidance (only for what was tested)

| If your workload looks like... | What the evidence so far supports |
|---|---|
| Append-mostly with increasing keys (logs, time series, auto-increment ids), fits or mostly fits in RAM | A B-tree database is fine: Postgres matched or beat everything except in-memory stores. |
| Random-key inserts into a table much larger than RAM | Expect a large penalty on Postgres (-39%) and bigger on MongoDB (-92%). Prefer sequential/time-ordered keys, or a hash-partitioned or batch-merge engine (ClickHouse was flat). |
| Pure caching / in-memory | Memcached and Redis led every ingest run, but both have hard memory behaviour (evict vs refuse) at scale. |
| Wide-scale write path on Cassandra-style LSM | Not demonstrated here. It needs more memory than 2 GB for sustained ingest, and a multi-node test; this single-node setup does not show its scale-out benefit. |
| Batch loading analytics data | ClickHouse was slowest in the first tier (4.4K rec/s at batch 100, 200 B records, one secondary index, as-shipped settings) yet 250-350K rec/s at the same batch size in the LSM matrix (100 B, no secondary index, relaxed durability). We did not isolate which of those differences mattered (the skip index and the async-insert setting are the suspects), so treat ClickHouse's first-tier number as configuration-dependent. |

Not yet tested at all, so no guidance: reads (point, range, deep pagination), mixed read/write, updates and deletes,
secondary-index lookups, aggregations, large values, hot keys, cold vs warm cache, transactions, TTL, crash durability and failover.
The test-plan table in `README.md` tracks them.

## 6. Reproducing

```bash
scripts/run-all.sh                                        # first single-node ingest tier
scripts/run-replicated.sh                                 # replication smoke tier
scripts/run-lsm-vs-btree.sh                               # LSM vs B-tree matrix (hours); see script header for knobs
python -I scripts/analyze_lsm_vs_btree.py                 # charts 06-08 (needs matplotlib)
```
