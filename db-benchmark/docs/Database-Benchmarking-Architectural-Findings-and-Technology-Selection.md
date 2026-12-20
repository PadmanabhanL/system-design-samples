# Database Benchmarking – Architectural Findings and Technology Selection

*A controlled single-machine study of eight databases: what the numbers say about how workload shape, configuration, storage architecture and operational limits determine performance.*

> **How to read this document.** It does **not** claim that any database is universally better than another. Every result
> is tied to the workload, configuration and resource limits under which it was measured, and each section states what the
> evidence does *not* support. The useful output is the set of mechanisms and decision rules, not a leaderboard.
> Charts are in [`charts/`](charts/) and the raw per-run data is in [`data/`](data/).

---

## 1. Objective and scope

**Objective.** Understand where the strengths and weaknesses of different database families come from, by measuring them
under controlled conditions and tying each result to an internal mechanism (B-tree vs LSM storage, write-ahead logging and
fsync, replication acknowledgement, in-memory hashing, memory limits).

**The question that shaped the second half of the work.** A common guideline says *LSM-tree databases write faster than B-tree
databases*. We treated that as a hypothesis to test, not a fact to confirm, by varying the two conditions under which it should
depend: **key arrival order** and **data size relative to RAM**.

**Databases covered (and the family each represents):**

| Family | Database (version) |
|---|---|
| Relational, B-tree, WAL | PostgreSQL 18.7 |
| Document store, B-tree (WiredTiger) | MongoDB 8.3.18 |
| LSM wide-column | Apache Cassandra 5.0.9 |
| NewSQL, distributed SQL on an LSM (Pebble) | CockroachDB 26.4.3 |
| Column-oriented analytics (merge-tree) | ClickHouse 26.11.23.9 |
| In-memory data structure store | Redis 8.12.2 |
| In-memory cache | Memcached 1.6.47 |
| Managed key-value API (local emulator) | DynamoDB Local |

**In scope:** bulk ingestion; the effect of batch size, thread count, durability setting, key order, data size and
replication acknowledgement level on write throughput; write amplification measured at the disk; verified point reads at
cached and larger-than-RAM sizes; 3-node replication for five of the databases.

**Out of scope (not measured, so no conclusions are drawn):** range queries and secondary-index lookups, aggregations,
updates and deletes, multi-row transactions, TTL, hot-key skew, crash durability, failover and availability, multi-node scale-out
beyond three nodes, and any production-hardware behaviour.

---

## 2. Test environment

| | |
|---|---|
| Host | Apple M4 Pro laptop, 12 cores, 48 GB RAM, macOS |
| Container runtime | Docker Desktop (VM with 12 CPUs, 7.75 GiB RAM, virtual disk on the host SSD) |
| Per-database limits | **2 GB RAM (no swap) and 2 CPUs per container**, enforced with `mem_limit`, `memswap_limit`, `cpus` |
| Isolation | one database (or one cluster) running at a time; all other benchmark containers stopped and the target recreated **fresh** for each run |
| Load generator | Java 25 (SapMachine) on the host, outside the container; Spring Boot used only as a launcher |
| Client drivers | native drivers in the measured path: PostgreSQL JDBC, MongoDB sync driver, DataStax Cassandra driver, Lettuce (Redis), spymemcached, clickhouse-jdbc, AWS SDK v2 (DynamoDB). **No ORM / Spring Data**, because an ORM would add its own overhead to every database and blur the comparison |
| Latency recording | HdrHistogram; per-second throughput time series for every run |
| Topology | single node for all eight; 3-node clusters for Postgres, MongoDB, Redis, Cassandra and CockroachDB |
| Memory and disk observation | peak container memory and on-disk size from the Docker CLI; **bytes written to disk from Docker block-I/O counters** |

Two properties of this environment shape every result and are carried into section 9: the container disk is a **fast virtual SSD**
(cheap fsync, cheap random I/O), and each database gets only **2 CPUs and 2 GB**, which is a constrained setting for engines
designed for large memory and many nodes.

---

## 3. Workload definitions

All workloads use one synthetic record shape so databases are compared on equal data: a 14-character string key
(`rec-0000000042`), a user id, a timestamp, a category, an amount and a random alphanumeric payload (100 B or 200 B).
Records are generated deterministically from a seed, so every run and every database receives identical data.

| Workload | What it does | Varied factors |
|---|---|---|
| **Ingest** (first tier) | Insert 1M records as fast as possible, closed loop | batch size (1, 100), threads (1, 8, 32), one secondary index, each database "as shipped" |
| **Ingest at scale** (LSM vs B-tree) | Insert 1M or 20M records, zero secondary indexes, matched durability | **key order** (sequential vs random), **data size** (cached vs several times RAM), replication ack on clusters |
| **Point read** | Load N records, settle, warm up, then read uniformly random existing keys; every read is verified | data size (1M vs 20M), threads (1, 8, 32) |
| **Replica lag** (smoke level) | Probe how long an acknowledged write takes to become visible on a replica | idle vs background write load |

**Definitions used throughout.**

- **Sequential keys:** record *i* gets key *i*, so keys arrive in increasing order (like an auto-increment id or timestamp).
- **Random keys:** the same records, but each key is the result of a one-to-one scrambling of *i* (a Feistel permutation over the same 10-digit
  space), so there are no duplicates and the key width is identical, but arrival order is unordered (like a UUIDv4).
- **Small data:** 1M records, which fits in the 2 GB container. **Large data:** 20M records, roughly 5–7 GB on disk, several times the container's RAM.
- **Durability levels:** `shipped` (the database's own default), `relaxed` (acknowledge before fsync, flush about once per second), `strict` (fsync before acknowledge).
- **Replication ack levels (clusters):** `leader` (primary only), `quorum` (a majority of replicas), `all` (every replica).

---

## 4. Benchmark methodology

**Load model.** Closed loop: *N* threads, each with its own connection, each issuing the next operation as soon as the previous one returns. Only the database
call is timed; record generation is outside the timed region. This measures peak sustainable throughput and its latency distribution, not behaviour under a fixed arrival rate.

**Controls applied.**

1. **Fresh container per measurement cell**, with all other benchmark containers stopped, so a previous run's data, caches or compaction debt cannot leak in.
2. **Warm-up for reads:** each point-read measurement is preceded by a settle period after loading and a read warm-up of at least 5 s, so caches are populated before timing starts.
3. **Matched durability** in the LSM experiment (single node `relaxed`; CockroachDB `shipped` because it cannot relax; clusters `shipped`). The first tier ran each database as shipped and is labelled as such.
4. **Verification, not trust.** After ingest the harness counts what is actually stored and flags a mismatch with what was acknowledged. Every point read checks that the right record came back; a miss is an error, so an evicting cache cannot look fast.
5. **Time caps.** Each run is capped (300–600 s); a slow configuration reports the partial progress it made, and the record counts make clear which runs were capped.
6. **Write amplification** is computed as bytes written to disk by the container (Docker block I/O) divided by bytes ingested (payload + 64 B), divided by node count for clusters, with a second reading 10 s after the run to include background flush, checkpoint and compaction work.
7. **Repetition.** The four main single-node write cells (Postgres, MongoDB, CockroachDB, ClickHouse) were run **three times**, and the **median run** is reported; the spread between the fastest and slowest was 1.01–1.14×. Other cells, the cluster matrix and the read tests are single runs.

**Methodology problems found and fixed during the work** (listed because they change how much to trust earlier numbers):

| Problem | Effect | Fix |
|---|---|---|
| CockroachDB cannot run a relaxed-durability mode | a "relaxed" run would silently have used a different guarantee | harness refuses unsupported durability levels; CockroachDB runs at `shipped` and is labelled |
| Cassandra's final `count(*)` over millions of rows exceeded the server read timeout | a finished run was discarded | count in token-range slices; a failed verification keeps the run with `stored=-1` |
| Postgres replica entrypoint left a replication slot behind after a failed first attempt | 3-node Postgres cluster failed to start repeatedly | entrypoint drops a stale slot before retrying |
| Docker Desktop on macOS makes request round trips (~0.13 ms) a floor on latency | single-record numbers mostly measure the network | reported explicitly; batching used to expose engine differences |

**Reproducibility.** All code, scripts and data live in this repository. `scripts/run-all.sh` (first tier), `scripts/run-lsm-vs-btree.sh`
(key order × size, single node and clusters), `scripts/run-reads.sh` (point reads) and `scripts/analyze_lsm_vs_btree.py` (charts, medians and spread)
reproduce the results; the raw run-level CSVs are in [`data/`](data/).

---

## 5. Results and graphs

### 5.1 First tier: batching, concurrency and memory (single node, 1M records, as-shipped settings)

200 B records, one secondary index, durability as each database ships. Treat these as *configuration-dependent*, because durability was not matched.

Batching (100 records per request vs 1, at 8 threads) helped every database, by very different amounts:

| Cassandra | CockroachDB | Redis | Postgres | Memcached | MongoDB | ClickHouse |
|---|---|---|---|---|---|---|
| ×4.9 | ×7.2 | ×10 | ×12 | ×19 | ×20 | ×100 |

![Batching effect](charts/02-batching-effect.png)

At 100 records per request and 8 threads: Memcached 599K records/s, Redis 267K, Postgres 212K, MongoDB 161K, CockroachDB 75K, Cassandra 26K, ClickHouse 4.4K.
Past 8 threads, throughput *fell* on Postgres (−33%), Cassandra (−28%) and MongoDB (−14%), and rose on Redis (+27%) and ClickHouse (+279%).

![Throughput by thread count](charts/03-thread-scaling.png)

Cassandra and CockroachDB used 2,045 MB and 1,992 MB of the 2,048 MB limit.

![Peak memory](charts/05-memory.png)

Raw data: [`data/01-first-tier-ingest.csv`](data/01-first-tier-ingest.csv). Observed run-to-run noise for single cells was a median of about 1.06× (max/min), with a few outliers up to 3×.

> **Why this tier is not a ranking.** It used sequential keys, data that fits in RAM, a single node and a different durability setting per database. A reader who takes
> "Postgres 212K vs Cassandra 26K" from it has measured a B-tree's best case, not a database comparison. Section 5.2 tests the conditions this tier left out.

### 5.2 Key order × data size (single node, matched durability, 3-run median)

The test of the "LSM writes faster than B-tree" guideline. 100 B payload, no secondary indexes, 8 threads, batch 100.

**Large data (20M records, several times RAM):**

| Database (engine) | Sequential keys (rec/s) | Random keys (rec/s) | Random as % of sequential | Disk bytes written per byte ingested (after background work settles), sequential → random |
|---|---|---|---|---|
| MongoDB (B-tree) | 393K | 30K † | **8%** | 3.0 → **37** |
| CockroachDB (LSM) | 136K | 24K † | **18%** | 3.7 → **17** |
| Postgres (B-tree) | 289K | 175K | **61%** | 7.2 → **17** |
| ClickHouse (merge-tree) | 255K | 236K | 93% | 2.3 → 2.3 |
| Redis (hash, in-memory) | 491K | 476K | 97% | stopped at its memory limit after ~3.8M records |
| Memcached (hash, in-memory) | 346K | 344K | 99% | evicted 66% of the records |
| Cassandra (LSM) | failed (see 5.5) | 38K (8M records) | n/a | n/a → 5.9 |

† capped at 600 s: rate is over a partial load (MongoDB 17.8M and CockroachDB 14.5M records).
MongoDB, CockroachDB, Postgres and ClickHouse are the median of three runs (spread 1.01–1.14×); the rest are single runs.

![Random-key penalty](charts/06-key-order-penalty.png)

**Small data (1M records, fits in RAM):** Postgres 106% (no penalty), ClickHouse 101%, Cassandra 110%, Redis 99%, DynamoDB Local 99% — but MongoDB 44% and CockroachDB 54% had a penalty even here.

![Write amplification](charts/07-write-amplification.png)

The per-second view shows the mechanism: Postgres with random keys *decays steadily* as the index outgrows memory, while with sequential keys it stays flat; CockroachDB and MongoDB with random keys fall steeply in the first minute and settle low.

![Throughput over time](charts/08-throughput-over-time.png)

Raw data: [`data/02-…`](data/02-lsm-vs-btree-run1.csv), [`03-…`](data/03-lsm-vs-btree-run2.csv), [`04-…`](data/04-lsm-vs-btree-run3.csv).

### 5.3 Replication: acknowledgement level × key order (3-node clusters, large data)

Durability `shipped`. Records per second. † = capped at 300 s before 20M records (partial-run average).

| Cluster | Keys | leader | quorum | all |
|---|---|---|---|---|
| Postgres | sequential | 248K | 181K | 136K |
| Postgres | random | 55K † | 45K † | 52K † |
| MongoDB | sequential | 165K | 145K | 87K |
| MongoDB | random | 29K † | 27K † | 25K † |
| Cassandra | sequential | 44K † | 33K † | 31K † |
| Cassandra | random | 43K † | 33K † | 31K † |
| CockroachDB (quorum is its only mode) | sequential / random | — | 107K / 33K † | — |
| Redis (stopped near 3.5M records at its memory limit) | sequential | 448K | 372K | 355K |

![Replication ack cost](charts/09-replication-ack-cost.png)

On small data the Postgres ack levels were indistinguishable (263K / 280K / 282K): a batch of 100 amortises the extra standby round trip. The Postgres random-key numbers do not order by ack level (55K, 45K, 52K); that is noise around a slow, capped load. Single runs. Raw data: the same CSVs as 5.2 (`nodes=3` rows) and the earlier smoke-level [`data/06-…`](data/06-replication-smoke-ingest.csv), [`data/07-…`](data/07-replica-lag-smoke.csv).

### 5.4 Point reads (single node, verified, uniform random keys)

Reads per second at 1 / 8 / 32 threads. Single runs.

| Database | 1M records (cached) | 20M records (several times RAM) | p99 at 8 threads, 1M → 20M |
|---|---|---|---|
| Postgres | 7.6K / 33K / 46K | 4.8K / 16.6K / 19.5K | 0.39 → 1.35 ms |
| MongoDB | 7.2K / 30K / 33K | 3.5K / 16.8K / 12.4K | 0.45 → 0.91 ms |
| CockroachDB | 4.9K / 20K / 26K | 3.6K / 12.0K / 12.4K | 1.24 → 1.85 ms |
| ClickHouse | 448 / 459 / 399 | 381 / 346 / 272 | 86 → 89 ms |
| Redis | 7.3K / 28K / 36K | not run | 0.64 ms |
| Memcached | 7.4K / 31K / 48K | not run | 0.46 ms |
| DynamoDB Local (200k records) | 2.7K / 11.5K / 11K | not run | 2.2 ms |
| Cassandra | no result (see 5.5) | not run | — |

![Point reads](charts/10-point-reads.png)

Raw data: [`data/05-point-reads.csv`](data/05-point-reads.csv).

### 5.5 Negative and incomplete results (reported deliberately)

- **Cassandra on a single 2 GB node could not sustain heavy ingest.** In the packaged data the 8M-record sequential load died at 2.77M records (lost connection), while the 8M random-key load completed at 38K records/s with peak memory at the 2,047 MB limit. Earlier attempts at 2.8M–16M records were killed by the kernel for exceeding memory (confirmed with `docker inspect`, `OOMKilled=true`); those runs are not in the packaged CSVs. Its 1M-record load for the read test also failed on every attempt, even on a settled machine, so Cassandra has **no point-read results**. It operates at its memory ceiling and fails unpredictably there. The 3-node cluster (6 GB in total) completed 9–13M records within the time cap (1–13 write errors per run).
- **Redis and Memcached cannot hold the large data set in 2 GB**: Redis rejected writes (1,007 errors) and Memcached evicted 66%. Their large-size throughput describes the memory policy, not disk behaviour.
- **DynamoDB Local** hit a limit at roughly 290k items, so it was tested only at 200k records; its timings are an API emulator's and are not representative of the managed service.
- **ClickHouse** dropped 37,300 of 20M records (66 errors) in one of the three large random-key runs because of its 1.1 GiB memory limit; the other two runs were clean, and the reported median is from a clean run. The harness now wipes and retries a failed load with fewer threads.

---

## 6. Ten observations

1. **Request shape matters more than the database choice.** Sending 100 records per request instead of 1 sped up every database, from ×4.9 (Cassandra) to ×100 (ClickHouse). With one record per request, most of the time is spent on the round trip.
2. **Durability is a performance parameter, not a footnote.** The fsync-before-acknowledge setting can matter more than the engine, so a fair comparison must match it. The first tier did not, and is labelled as such.
3. **More concurrency is not always faster.** On 2 CPUs, Postgres, Cassandra and MongoDB got slower past 8 threads while Redis and ClickHouse kept gaining; tail latency rose almost everywhere.
4. **Key order matters only once data outgrows memory.** At 1M records Postgres showed no random-key penalty (106%); at 20M records random keys cut throughput by 39% on Postgres and 92% on MongoDB.
5. **"LSM is faster for writes" was not confirmed on this hardware.** CockroachDB is an LSM and lost 82% under random keys; Cassandra was slower than Postgres in every run. The structural advantage of an LSM depends on random I/O being expensive, and a fast local SSD understates it.
6. **Hash-placed stores are indifferent to key order.** Cassandra, Redis, Memcached and DynamoDB stayed at 97–110% with random keys, and ClickHouse at 93%. They act as control cases and say nothing for or against LSM trees.
7. **The mechanism is visible in disk writes.** With random keys on large data MongoDB wrote about 37× the bytes it ingested, Postgres and CockroachDB 17×, ClickHouse about 2×. The slowdown tracks the extra bytes.
8. **Stricter replication acknowledgement costs throughput under load.** On 3-node clusters waiting for all replicas cost about 45% (Postgres, MongoDB) and 21% (Redis) at large sequential load and almost nothing at small size, where batching hides the extra round trip.
9. **Cached point reads measure the network; larger-than-RAM reads measure the engine.** At 1M records Postgres, MongoDB, Redis and Memcached were within about 15% of each other at 8 threads; at 20M, throughput fell 40–50% on three engines and Postgres's slowest read rose from about 3 ms to 779 ms. ClickHouse manages only ~350–450 reads/s because it scans a whole granule per key.
10. **Memory limits are part of each design.** Redis refused writes, Memcached evicted, and a single 2 GB Cassandra node was repeatedly killed. A throughput figure is meaningless if the data does not fit or the process does not survive.

---

## 7. Five architectural lessons

1. **Treat key design as an architecture decision, not an implementation detail.** For a sorted-index (B-tree) store, time-ordered or sequential identifiers (UUIDv7, snowflake-style ids) keep inserts at the right edge of the index; random identifiers move the cost to disk once data exceeds RAM. If the key pattern cannot be controlled, prefer a design that hashes keys.
2. **Design the write path around the round trip.** Batching, pipelining and bulk-load interfaces delivered larger gains than any engine swap. Establish the batch shape the application can produce before comparing engines.
3. **The storage structure explains behaviour, but the product dominates the outcome.** "LSM" and "B-tree" describe one layer. CockroachDB and Cassandra are LSM-based yet behave very differently from each other and from the folklore, because SQL, Raft replication, MVCC, range splitting, the JVM and compaction policy all add cost. Reason from the mechanism, and then measure the product.
4. **Consistency and durability are tunable cost centres; specify them like latency targets.** Fsync policy and replication acknowledgement changed throughput substantially. A requirement such as "acknowledged writes survive a node loss" implies a measured price, and benchmarks that do not hold it constant compare different guarantees.
5. **Size for the working set and design for the failure at the limit.** Behaviour changes regime when data exceeds memory (random-key penalty, read throughput halving, tail latency), and each database fails differently at its limit (reject, evict, die). Capacity planning must test beyond RAM and decide what failure is acceptable.

---

## 8. Database selection recommendations

These are **conditional recommendations** tied to the conditions measured. They are starting hypotheses to validate on production-like hardware, not rankings.

| If your workload looks like… | What this evidence supports | What it does not tell you |
|---|---|---|
| Transactional records with increasing keys (orders, events), data mostly within memory | A B-tree relational store (Postgres) performed at or near the top of the durable stores, and showed no key-order penalty at small size | How it behaves with many secondary indexes, concurrent updates or at much larger scale |
| Random or unordered keys (UUIDv4, user-supplied ids) with data far larger than memory | Expect large penalties on sorted-index engines (Postgres −39%, MongoDB −92% at 20M). Prefer time-ordered ids, or a hash-placed or batch-merge design (Cassandra, DynamoDB-style, ClickHouse were unaffected by key order) | Real-disk behaviour, where the gap could be larger |
| Caching or ephemeral state that must be very fast | Redis and Memcached led every ingest test and matched Postgres on cached reads | Both have hard memory behaviour (Redis rejects writes, Memcached evicts); neither held the 20M set in 2 GB |
| Analytics and bulk loading, scans and aggregates over large tables | ClickHouse ingested 236–255K records/s at 20M with ~2× write amplification and no key-order sensitivity | It was poor at single-key reads (~350–450/s). Aggregation speed was **not measured** here |
| Very high write volume across many nodes with tunable consistency | Not demonstrated. Cassandra's 3-node cluster sustained 9–13M-record loads, but its single-node 2 GB behaviour was fragile and slower than Postgres | Scale-out advantages were outside the experiment |
| Distributed SQL with strong consistency across nodes | CockroachDB ran correctly on 3 nodes with quorum acknowledgement; throughput was lower than single-node Postgres and fell sharply with random keys | Multi-region behaviour, rebalancing and failover were not tested |
| A managed key-value service | DynamoDB Local was used only to exercise the API; its numbers are not meaningful | Anything about the managed service's performance or cost |

**How I would proceed in a real selection:** (1) capture the real key pattern, record size, read/write mix and index set; (2) fix the durability and replication guarantee the business needs; (3) run this harness against a sample of the real workload on production-like hardware, at a data size larger than memory; (4) judge on p99 latency at the expected request rate and on behaviour at the limit, not on peak throughput.

---

## 9. Limitations and threats to validity

**Environment (the largest threat to generalising).**
- **Single machine, Docker Desktop on macOS.** The container disk is a virtual SSD, so fsync and random I/O are cheap. This most likely **understates** the random-key penalty of B-tree engines and the benefit of an LSM, which both depend on random-I/O cost.
- **Small, fixed resources:** 2 CPUs and 2 GB per container. Several systems (Cassandra, ClickHouse, CockroachDB) are designed for far more memory and many nodes. Cassandra's failures here may not appear at normal sizing.
- **Shared host:** the load generator and the Docker VM share the same machine, and network round trips through the VM (~0.13 ms) form a latency floor that hides small engine differences.
- **Mostly single-node.** Replication was tested on 3-node clusters on one host, so there was no real network, no cross-zone latency and no failure injection. "All-replica" acknowledgement is cheaper here than in production.

**Statistical.**
- **Few repetitions.** The four main write engines have three runs (spread 1.01–1.14×); everything else is a single run. Earlier single-run cells showed outliers up to ~3×, so differences smaller than about 1.5× in single-run results should not be treated as evidence.
- **Capped runs report partial-load averages** (MongoDB and CockroachDB random-key, most cluster random-key runs, all large Cassandra runs); a partial run underweights the late, slower phase.
- **Closed-loop load.** It measures peak throughput, which hides queueing behaviour and does not reproduce a fixed request rate; coordinated-omission effects are not corrected.

**Construct validity (are we measuring what we claim?).**
- **Durability is matched approximately, not identically.** `relaxed` means different things per engine (Postgres `synchronous_commit=off`, Redis append-only file every second, Cassandra group commit). Cockroach could not be relaxed and ran `shipped`.
- **Write amplification is approximate.** Bytes ingested are estimated as payload + 64 B per record, and disk writes come from container block-I/O counters. Ratios between databases are meaningful; absolute values are indicative. Cluster values are divided by node count.
- **Synthetic data and workload.** One record shape, uniform random reads, no skew, no secondary indexes in the main matrices, no mixed read/write traffic, no updates or deletes.
- **Product versions and configuration.** Results are for the specific versions listed in section 1 with minimal tuning; other versions or expert tuning may differ materially (for example, ClickHouse's large jump between the first-tier and LSM-experiment runs was not isolated: the runs differed in secondary index and durability setting as well as batch handling).
- **Emulated and in-memory products.** DynamoDB Local is not DynamoDB; Redis and Memcached results are bounded by their memory policy.

**What was not tested**, and so supports no conclusion: range scans and secondary-index lookups, aggregations, updates and deletes, transactions, TTL, hot keys, crash durability, failover and availability, replica lag in the main matrix, and Cassandra reads on a single node.

**Internal consistency of this report.** Every number above comes from the CSV files in [`data/`](data/); where a figure is a median of three runs this is stated, and where it is a single run, or a capped partial run, this is also stated.

---

*Companion material: [`../REPORT.md`](../REPORT.md) (working notes), [`../README.md`](../README.md) (harness, ground rules and test plan), [`charts/`](charts/), [`data/`](data/).*
