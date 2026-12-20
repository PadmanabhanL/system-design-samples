# Kafka + SAGA — learning PoC

A deliberately small **Order Processing System** for learning:

* **Kafka basics**: producer, consumer, consumer groups, partitioning, offset management
* **Reliability**: retry, dead letter queue (DLQ), idempotent consumer
* **Delivery guarantees**: at-most-once, at-least-once, exactly-once, compared side by side
* **SAGA Orchestration** and **SAGA Choreography**, running the *same* business flow
* **Production patterns** (section 8): transactional outbox, saga timeouts with full compensation,
  DLT re-drive, correlation ids, a 3-broker replicated cluster, an end-to-end smoke test

> This is a learning exercise, not production code. What is still missing is listed in
> [What is still left out](#10-what-is-still-left-out).

---

## 1. The big picture

```
                    ┌──────────────────────────── Kafka (1 broker, every topic has 3 partitions) ────────────────────────┐
                    │                                                                                                    │
 POST /orders ─▶ ┌──────────────┐  saga.inventory.commands  ┌───────────────────┐                                         │
                 │ order-service│ ─────────────────────────▶│ inventory-service │  ORCHESTRATION                          │
                 │  :8081       │  saga.payment.commands    ├───────────────────┤  commands ──▶ participants             │
                 │              │ ─────────────────────────▶│ payment-service   │  replies  ◀── saga.replies             │
                 │ orchestrator │ ◀───── saga.replies ───── │  :8083            │                                         │
                 │      +       │                           └───────────────────┘                                         │
                 │ choreography │  order.events / inventory.events / payment.events                                     │
                 │  participant │ ◀───────────────────────▶  (everyone publishes facts,   CHOREOGRAPHY                    │
                 └──────────────┘                            interested services react)                                 │
                        │ order.events (ORDER_CONFIRMED / ORDER_CANCELLED)                                              │
                        ▼                                                                                               │
                 ┌──────────────────────┐   groups: notification-email, notification-sms  (+ Redis for de-dup)         │
                 │ notification-service │   + DLQ monitor on every *.DLT topic                                         │
                 │  :8084               │                                                                              │
                 └──────────────────────┘                                                                              │
                 ┌──────────────────────┐   lab.events / lab.output / lab.partitioning                                │
                 │ kafka-lab  :8085     │   delivery-guarantee experiments, partitioning, offset rewind               │
                 └──────────────────────┘                                                                              │
                    └────────────────────────────────────────────────────────────────────────────────────────────────────┘
   Postgres :5432 (orders_db, inventory_db, payment_db, lab_db)   Redis :6379   Kafka UI :8090
```

| Module | Port | What to look at |
|---|---|---|
| `common` | – | the message contract ([SagaMessage](common/src/main/java/com/poc/common/SagaMessage.java)), [Topics](common/src/main/java/com/poc/common/Topics.java), the producer ([MessagePublisher](common/src/main/java/com/poc/common/MessagePublisher.java)), **outbox** ([JdbcOutbox](common/src/main/java/com/poc/common/JdbcOutbox.java)), **retry + DLQ** ([KafkaErrorHandlingConfig](common/src/main/java/com/poc/common/KafkaErrorHandlingConfig.java)), correlation ids ([CommonConfig](common/src/main/java/com/poc/common/CommonConfig.java)) |
| `order-service` | 8081 | **orchestrator** ([OrderSagaOrchestrator](order-service/src/main/java/com/poc/order/OrderSagaOrchestrator.java)), **choreography** ([OrderChoreographyHandler](order-service/src/main/java/com/poc/order/OrderChoreographyHandler.java)), **saga timeouts** ([SagaTimeoutWatcher](order-service/src/main/java/com/poc/order/SagaTimeoutWatcher.java)) |
| `inventory-service` | 8082 | **idempotent consumer, Postgres flavour** ([InventoryService](inventory-service/src/main/java/com/poc/inventory/InventoryService.java)), compensation, optimistic locking |
| `payment-service` | 8083 | idempotency through a business key (one payment per order), refunds |
| `notification-service` | 8084 | **consumer groups**, **retry/DLQ** scenarios, **idempotent consumer, Redis flavour**, DLQ monitor, **DLT re-drive** ([DlqRedriveController](notification-service/src/main/java/com/poc/notification/DlqRedriveController.java)) |
| `kafka-lab` | 8085 | **delivery guarantees** ([LabConsumers](kafka-lab/src/main/java/com/poc/lab/LabConsumers.java)), producer acks ([LabKafkaConfig](kafka-lab/src/main/java/com/poc/lab/LabKafkaConfig.java)), **partitioning**, **offsets** ([LabController](kafka-lab/src/main/java/com/poc/lab/LabController.java)) |

Every log line that matters has a tag you can grep for:
`[PRODUCE]` `[CONSUME]` `[OUTBOX]` `[SAGA-ORCHESTRATION]` `[SAGA-CHOREOGRAPHY]` `[SAGA-TIMEOUT]` `[RETRY]` `[DLQ]` `[DLQ-MONITOR]` `[DLQ-REDRIVE]` `[IDEMPOTENCY]` `[INVENTORY]` `[PAYMENT]` `[NOTIFY]` `[PARTITIONING]`.
Lines produced while handling a Kafka record also carry `[order=<id>]`, so `grep "order=42" logs/*.log` follows one order through every service.

---

## 2. Run it

Prerequisites: Java 25, Maven, Docker.

```bash
cd kafka-saga-poc
./scripts/start-all.sh          # docker infra + topics + build + all 5 apps (logs in ./logs)
tail -f logs/*.log              # in another terminal
open http://localhost:8090      # Kafka UI: topics, partitions, messages, consumer groups, lag

python3 scripts/smoke-test.py   # end-to-end checks of every scenario (~2 min, prints PASS/FAIL)

./scripts/stop-all.sh           # stop the apps
./scripts/stop-all.sh --infra   # ... and the docker containers
./scripts/stop-all.sh --wipe    # ... and delete all docker data (fresh start)

CLUSTER=1 ./scripts/start-all.sh  # same, on a 3-broker Kafka cluster (run --wipe before switching)
```

You can also run each app from IntelliJ (`*Application.main`) after `docker compose up -d --wait && docker compose up kafka-init`.
[requests.http](requests.http) has every request below, ready to click.
For a guided, step-by-step walkthrough with assertions, open the **Bruno collection** in [bruno/](bruno/README.md)
(every flow: both sagas, idempotency, retry/DLQ, timeouts, delivery guarantees), or run it headless with
`cd bruno && npx @usebruno/cli run --env local`.

---

## 3. Kafka fundamentals

### Producer
[MessagePublisher](common/src/main/java/com/poc/common/MessagePublisher.java) wraps `KafkaTemplate`:
* **key = orderId**: all messages of one order go to the same partition, so they are consumed in order.
* `send()` is **asynchronous** (returns a `CompletableFuture`). The lab's `/lab/produce` calls `.get()` to make it synchronous and show the partition and offset you got back.
* It sends **after the DB commit**. Otherwise a consumer could react to "order 5 created" before order 5 is visible in the DB.
* `acks=all` + `enable.idempotence=true`: the broker removes duplicates caused by the producer's own retries.

### Consumer & consumer groups
* A **consumer group** shares the work of a topic: **each partition is owned by exactly one consumer in the group**.
* **Different groups** each get **every** message (publish/subscribe).
* In this PoC, `order.events` is read by 4 groups: `notification-email`, `notification-sms`, `inventory-choreography`, `dlq-monitor`… and each sees everything.

**Experiment: rebalancing.** Start a second notification instance:
```bash
java -jar notification-service/target/notification-service-0.0.1-SNAPSHOT.jar --server.port=8094
grep "partitions assigned" logs/notification-service.log
```
| listener | instance 1 alone | after instance 2 joins |
|---|---|---|
| email (`concurrency=1`) | `[0,1,2]` | instance 1 `[0,1]`, instance 2 `[2]` |
| sms (`concurrency=3`) | one partition per thread | 6 consumers, 3 partitions, so **3 sit idle** (`[]`) |

**Lesson: the number of partitions is the maximum parallelism of a consumer group.**

### Partitioning
```bash
curl -XPOST "localhost:8085/lab/partitioning?keys=alice,bob,carol,VIP-1,VIP-2&perKey=3"
# {"partitionsPerKey":{"VIP-1":[0],"VIP-2":[0],"alice":[2],"bob":[1],"carol":[1]}}
grep PARTITIONING logs/kafka-lab.log   # each key always on the same thread, seq 1,2,3 in order
```
* Default partitioner: `murmur2(key) % partitions`, so the same key always goes to the same partition, which keeps ordering **per key**.
* [VipPartitioner](kafka-lab/src/main/java/com/poc/lab/VipPartitioner.java) is a custom partitioner that pins `VIP-*` keys to partition 0.
* No key (`null`): the sticky partitioner spreads batches across partitions, so there is **no ordering**.
* Adding partitions later **re-maps keys**, which breaks per-key ordering for in-flight data.

### Offset management
The offset is a bookmark: "this group has processed everything before offset N on partition P".
* Spring commits after each record (`ack-mode: record`, `enable-auto-commit: false`). The lab uses **manual** `ack.acknowledge()` to control the exact moment.
* `GET /lab/offsets` shows committed offset, log-end offset and **lag** per group/partition.
* `POST /lab/offsets/rewind?group=lab-at-least-once` stops the listener, moves the group back to the earliest offset and restarts it, so **everything is replayed**. (CLI: `kafka-consumer-groups.sh --reset-offsets --to-earliest --execute`. The group must be inactive.)
* `auto-offset-reset: earliest` only applies when a group has **no committed offset yet**.
* Transactional topics: commit/abort **markers** use offsets too, so offsets have gaps.

---

## 4. Delivery guarantees (kafka-lab)

The whole difference is **when the offset is committed relative to the work**:

| Guarantee | Order of operations | Crash in between ⇒ |
|---|---|---|
| **At-most-once** | commit offset → do work | message **lost** |
| **At-least-once** | do work → commit offset | message **redelivered** ⇒ work done **twice** |
| **At-least-once + idempotent consumer** | (de-dup check + work in one DB tx) → commit | redelivered, but **skipped** ⇒ "effectively once" |
| **Exactly-once (Kafka txn)** | produce output + commit input offset **in one Kafka transaction** | transaction aborted ⇒ nothing visible, retried |

Each consumer is its own group on `lab.events`, so one `produce` call feeds all of them at once.

### Experiment A: simulated crash (`fail-once`)
```bash
curl -XPOST localhost:8085/lab/reset
curl -XPOST "localhost:8085/lab/produce?count=5&instruction=fail-once"
curl localhost:8085/lab/stats
```
Actual result:

| consumer | side effects | duplicates | lost |
|---|---|---|---|
| at-most-once | 0 | 0 | **5** |
| at-least-once | 10 | **5** | 0 |
| idempotent | 5 | 0 | 0 |
| output-read-committed (downstream of exactly-once) | 5 | 0 | 0 |
| output-read-uncommitted (same topic) | 10 | **5** | 0 ← it sees the aborted records |

### Experiment B: a REAL crash (`slow` + `kill -9`)
```bash
curl -XPOST "localhost:8085/lab/produce?count=1&instruction=slow"   # consumers sleep 20 s at the critical point
kill -9 $(cat logs/kafka-lab.pid)                                    # within 20 s
./scripts/start-all.sh kafka-lab ; sleep 45 ; curl localhost:8085/lab/stats   # redelivered msg sleeps 20 s again
```
Actual result: at-most-once **lost** it (1 lost); at-least-once did it **twice**; idempotent once;
`output-read-committed` once, while `output-read-uncommitted` also saw the copy written by the killed
process's never-committed transaction. (The restarted producer reuses the same `transactional.id`, which
**fences** the dead one and aborts its open transaction.)

### Experiment C: producer side
```bash
curl -XPOST "localhost:8085/lab/produce?count=2&producer=fire-and-forget"            # acks=0  -> offset -1, no confirmation
curl -XPOST "localhost:8085/lab/produce?count=3&producer=transactional&abort=true"  # records written, then aborted
curl localhost:8085/lab/stats    # only 'events-read-uncommitted' saw the 3 aborted records ("lost" = -3, i.e. 3 extra)
```

### Experiment D: replay
```bash
curl -XPOST "localhost:8085/lab/offsets/rewind?group=lab-at-least-once"   # duplicates pile up
curl -XPOST "localhost:8085/lab/offsets/rewind?group=lab-idempotent"      # everything skipped
```
(`/lab/reset` clears the tables but not Kafka, so a replay includes older batches too.)

**Takeaways**
* Kafka's "exactly-once" covers **Kafka → Kafka** only (consume, transform, produce). It needs a transactional producer, `read_committed` consumers downstream, and offsets sent inside the transaction.
* For side effects **outside** Kafka (DB, email, payment API), the practical answer is **at-least-once + idempotent consumer**.
* At-most-once is fine only for data you can afford to lose (metrics, telemetry).

---

## 5. Retry & DLQ

Configured once in [KafkaErrorHandlingConfig](common/src/main/java/com/poc/common/KafkaErrorHandlingConfig.java), used by all saga services:
* **Blocking retry**: `DefaultErrorHandler` re-seeks and redelivers the same record 3 times, 1 s apart.
* Then the **DeadLetterPublishingRecoverer** writes it to `<topic>.DLT`, adding headers: exception, original topic/partition/offset, consumer group.
* **Non-retryable** exceptions go straight to the DLT: `IllegalArgumentException` (validation) and `DeserializationException` (malformed JSON, a "poison pill").
* The [DlqMonitor](notification-service/src/main/java/com/poc/notification/DlqMonitor.java) reads every `*.DLT` (`GET localhost:8084/notifications/dlq`).

The customerId triggers the scenarios (see [FakeNotificationProvider](notification-service/src/main/java/com/poc/notification/FakeNotificationProvider.java)):

| Request | What happens |
|---|---|
| `"customerId":"flaky"` | email/sms fail twice, **succeed on attempt 3** (`[RETRY]` x2, then `[NOTIFY] SENT … (attempt 3)`) |
| `"customerId":"poison"` | 4 attempts, then **DLT**. The order is still CONFIRMED: a failing notification doesn't affect the saga |
| `"customerId":"invalid"` | `IllegalArgumentException`: **no retries**, straight to the DLT |
| `"quantity":0` | inventory rejects it (non-retryable), so it goes to the DLT and no reply ever comes. After 30 s the **saga timeout** cancels and compensates the order (section 8.2) |
| malformed JSON (below) | `DeserializationException`, so it goes to the DLT, once per consumer group that read it |

```bash
echo 'this is {not json' | docker exec -i poc-kafka /opt/kafka/bin/kafka-console-producer.sh \
     --bootstrap-server localhost:9092 --topic order.events
```

Alternative not used here: **non-blocking retries** (`@RetryableTopic`, retry topics). They don't block the partition, but you lose ordering.

### Re-driving the DLT after a fix
A DLT is a parking lot, not a grave. Once the cause is fixed, move the messages back
([DlqRedriveController](notification-service/src/main/java/com/poc/notification/DlqRedriveController.java)):
```bash
curl -XPOST localhost:8081/orders -H 'Content-Type: application/json' -d '{"customerId":"poison"}'   # -> DLT
curl -XPOST localhost:8084/dlq/heal-provider                           # "deploy the fix"
curl -XPOST "localhost:8084/dlq/redrive?dltTopic=order.events.DLT"     # back to order.events
curl localhost:8084/notifications                                       # [EMAIL] to poison ... (attempt 5)
```
* Key and value bytes are copied unchanged, so the record lands on the same partition.
* Its own consumer group (`dlq-redrive`) remembers how far it got: a second call re-drives **0**.
* The record goes back to the **topic**, so **every** group on that topic gets it again. Here each
  poison message was in the DLT twice (the email and the sms group both parked it), so one copy was
  delivered and the second was skipped as a `DUPLICATE`. Re-drive is only safe because every consumer is idempotent.
* A re-driven message can be **stale**: re-driving order 8's `ORDER_CREATED` after the order had timed out
  was refused by inventory (`late RESERVE refused`) thanks to the compensation tombstone (8.2).

---

## 6. Idempotent consumer

Kafka gives at-least-once, so **every consumer must tolerate duplicates**. Three flavours appear in this PoC:

| Where | How |
|---|---|
| inventory-service | `processed_message(message_id PK)` table written **in the same DB transaction** as the stock change |
| payment-service | business key: `payment.order_id` is the PK, so an order can't be charged twice |
| notification-service | Redis key `processed:{group}:{messageId}` with TTL, **set only after the send succeeded** |
| order-service | the saga state machine: a reply that doesn't fit the current status is ignored |

`messageId` is deterministic (`{orderId}:{type}`), so a duplicate always has the same id. Try it:
```bash
curl -XPOST "localhost:8081/debug/orders/1/resend/ORDER_CONFIRMED?times=3"    # no 2nd email/sms
curl -XPOST "localhost:8081/debug/orders/1/resend/RESERVE_INVENTORY?times=2"  # stock unchanged
curl -XPOST "localhost:8081/debug/orders/1/resend/PROCESS_PAYMENT?times=2"    # not charged twice
grep IDEMPOTENCY logs/*.log
```

---

## 7. SAGA

Business flow: **Create order → Reserve inventory → Process payment → Confirm order**.
On payment failure: **Release inventory (compensation) → Cancel order**.

Seed stock: `P1`=100, `P2`=5, `P3`=0. Payment declines anything with `amount > 1000`.
Reset stock: `curl -XPOST localhost:8082/inventory/reset`.

```bash
# mode = ORCHESTRATION | CHOREOGRAPHY
curl -XPOST localhost:8081/orders -H 'Content-Type: application/json' \
     -d '{"customerId":"alice","productId":"P1","quantity":2,"amount":200,"mode":"ORCHESTRATION"}'   # happy path
#    ... "productId":"P3" ...        -> out of stock, cancelled, nothing to compensate
#    ... "amount":5000 ...           -> payment fails, inventory released, cancelled
curl localhost:8081/orders/1        # order + step-by-step timeline
```

### 7a. Orchestration: [OrderSagaOrchestrator](order-service/src/main/java/com/poc/order/OrderSagaOrchestrator.java)
```
Order ──RESERVE_INVENTORY──▶ Inventory ──INVENTORY_RESERVED──▶ Order
Order ──PROCESS_PAYMENT────▶ Payment   ──PAYMENT_COMPLETED───▶ Order ─▶ CONFIRMED
                                       ──PAYMENT_FAILED──────▶ Order ──RELEASE_INVENTORY──▶ Inventory
                                                                Order ◀──INVENTORY_RELEASED── ─▶ CANCELLED
```
Actual timeline for a payment failure (`GET /orders/3`):
```
[PENDING]         STEP 1 -> sent RESERVE_INVENTORY to inventory-service
[PAYMENT_PENDING] STEP 2 <- INVENTORY_RESERVED, sent PROCESS_PAYMENT to payment-service
[COMPENSATING]    COMPENSATE <- PAYMENT_FAILED (payment declined ...), sent RELEASE_INVENTORY
[CANCELLED]       <- INVENTORY_RELEASED, compensation finished, order CANCELLED
```

### 7b. Choreography: [OrderChoreographyHandler](order-service/src/main/java/com/poc/order/OrderChoreographyHandler.java), [InventoryListeners](inventory-service/src/main/java/com/poc/inventory/InventoryListeners.java), [PaymentListeners](payment-service/src/main/java/com/poc/payment/PaymentListeners.java)
```
ORDER_CREATED      ─▶ inventory reserves  ─▶ INVENTORY_RESERVED ─▶ payment charges ─▶ PAYMENT_COMPLETED ─▶ order confirms
INVENTORY_FAILED   ─▶ order cancels
PAYMENT_FAILED     ─▶ order cancels
ORDER_CANCELLED    ─▶ inventory releases its reservation  AND  payment refunds / blocks the charge (each on its own)
```
`ORDER_CANCELLED` is the single compensation trigger, whatever the reason (out of stock, payment failed, timeout).
Choreography participants ignore messages whose `mode` is `ORCHESTRATION`: those sagas are compensated by the orchestrator's commands.

Actual timeline for a payment failure:
```
[PENDING]            published ORDER_CREATED (no one is told what to do)
[INVENTORY_RESERVED] saw INVENTORY_RESERVED (payment-service reacts to it, not us)
[CANCELLED]          saw PAYMENT_FAILED, order CANCELLED (payment declined ...), published ORDER_CANCELLED
[CANCELLED]          saw INVENTORY_RELEASED (released 1 x P2)
[CANCELLED]          saw PAYMENT_CANCELLED (nothing to refund (FAILED))
```
(The last two come from different services and can arrive in either order.)

### Orchestration vs choreography

| | Orchestration | Choreography |
|---|---|---|
| Flow lives in | one class | spread over every service's listeners |
| Messages | commands + replies | events (facts) |
| Coupling | orchestrator knows all participants | services only know event types |
| Adding a step | change the orchestrator | change who listens to what, possibly in many services |
| Debugging | read one state machine | trace events across services (correlation id!) |
| Risk | orchestrator becomes a "god service" | cyclic event chains, nobody owns the big picture |
| Good for | complex flows, many steps | simple flows, few participants |

Both run at the same time without interfering because they use **different topics**.

---

## 8. Production patterns

### 8.1 Transactional outbox: [JdbcOutbox](common/src/main/java/com/poc/common/JdbcOutbox.java)
**Problem (dual write):** "update the DB" and "send to Kafka" are two systems; there's no transaction
across both. Crash in between, or Kafka down, and the message is lost or sent for a change that rolled back.

**Fix:** `MessagePublisher.publish()` only INSERTs into an `outbox` table, **in the same DB transaction**
as the business change. A relay (every 500 ms) sends unsent rows to Kafka in id order and marks them sent.
```
┌──── one DB transaction ─────┐
│ UPDATE orders  +  INSERT outbox │ ──▶ relay: SELECT ... FOR UPDATE SKIP LOCKED ──▶ Kafka ──▶ UPDATE sent_at
└─────────────────────────────┘
```
* Enabled with `poc.outbox.enabled: true` (order, inventory, payment). notification-service has no DB, so it keeps the simple after-commit send.
* The relay is **at-least-once** (crash after send, before marking): duplicates are harmless because consumers are idempotent.
* It stops at the first failure, which keeps per-order ordering. `SKIP LOCKED` lets several instances share the relay.
* Production variant: **Debezium CDC** tails the DB's write-ahead log instead of polling.

**Experiment: Kafka down.**
```bash
docker stop poc-kafka
curl -XPOST localhost:8081/orders -H 'Content-Type: application/json' -d '{"mode":"ORCHESTRATION"}'   # HTTP 200!
docker exec poc-postgres psql -U poc -d orders_db -c 'select id,topic,sent_at from outbox where sent_at is null'
grep "OUTBOX] Kafka unavailable" logs/order-service.log
docker start poc-kafka      # ~20 s later the row is relayed and the saga completes (CONFIRMED)
```

### 8.2 Saga timeouts + safe compensation: [SagaTimeoutWatcher](order-service/src/main/java/com/poc/order/SagaTimeoutWatcher.java)
A saga must never wait forever. Every 5 s, orders still waiting (`PENDING`, `PAYMENT_PENDING`,
`INVENTORY_RESERVED`) for longer than `poc.saga.timeout` (30 s) are timed out:
* **Orchestration:** `COMPENSATING`, then send **both** `RELEASE_INVENTORY` and `CANCEL_PAYMENT` (we can't know how far it got), and `CANCELLED` once `INVENTORY_RELEASED` arrives.
* **Choreography:** publish `ORDER_CANCELLED`; inventory and payment compensate themselves.

Compensations must be safe **whatever** happened before, including "the step hasn't happened *yet*":

| Compensation | step happened | step never happened | step happens LATER |
|---|---|---|---|
| release inventory | stock returned | store a `RELEASED` **tombstone** | late `RESERVE` is refused (`late RESERVE refused`) |
| cancel payment | **refund** (`REFUNDED`) | store a `CANCELLED` **tombstone** | late charge is refused (`NOT charging`) |

**Ordering helps:** commands for one order share a partition (key = orderId). In orchestration a
`PROCESS_PAYMENT` still queued in Kafka is always processed **before** the `CANCEL_PAYMENT`, so the result is "charge, then refund", never a lost refund.

**Experiment: payment-service down (both outcomes, actually observed):**
```bash
kill $(cat logs/payment-service.pid)
# create one ORCHESTRATION and one CHOREOGRAPHY order, wait ~40 s: both CANCELLED (timed out waiting for payment)
./scripts/start-all.sh payment-service
curl localhost:8083/payments
#   orchestration order: REFUNDED   (PROCESS_PAYMENT then CANCEL_PAYMENT, same partition => charge, then refund)
#   choreography order:  CANCELLED  (ORDER_CANCELLED happened to be read first => tombstone => late charge refused)
```
In choreography the two inputs come from **different topics**, so either order can happen; the tombstone makes both safe.
Optimistic locking (`@Version` on `Order`) protects the race between the watcher and a reply arriving at the same moment.

### 8.3 Correlation id in logs: [CommonConfig](common/src/main/java/com/poc/common/CommonConfig.java)
A `RecordInterceptor` puts the record key (orderId) into the logging MDC before each listener call;
`logging.pattern.correlation` prints it as `[order=42]`. `grep "order=42" logs/*.log` shows the whole
saga across all services. Next step in real systems: distributed tracing (Micrometer Tracing / OpenTelemetry)
propagating a trace id in Kafka headers.

### 8.4 Replication: 3-broker cluster ([docker-compose.cluster.yml](docker-compose.cluster.yml))
```bash
./scripts/stop-all.sh --wipe && CLUSTER=1 ./scripts/start-all.sh
docker exec poc-kafka-1 /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:29092 --describe --topic order.events
#   Partition: 0  Leader: 2  Replicas: 2,3,1  Isr: 2,3,1      (replication factor 3, min.insync.replicas 2)
```
| Brokers down | What we saw |
|---|---|
| 1 (`docker stop poc-kafka-3`) | leaders move, ISR shrinks to 2 (= min.insync.replicas): **everything keeps working**, orders CONFIRMED |
| 2 (`... poc-kafka-2` too) | writes time out (partition leaders gone; with combined broker+controller nodes the KRaft **controller quorum** is lost too, so no new leader can be elected). The order stays PENDING, its message waits in the **outbox** |
| back to 3 (`docker start ...`) | the outbox drains, the order is CONFIRMED, ISR back to 3 |

* `acks=all` + `min.insync.replicas=2` = a write is acknowledged only once **2 brokers** have it, so one broker can die without data loss.
* `acks=0/1` would keep "succeeding" with fewer replicas, and can lose data on failover.
* The smoke test passes unchanged on the cluster.

### 8.5 End-to-end smoke test: [scripts/smoke-test.py](scripts/smoke-test.py)
Runs against the live system and checks business outcomes: both saga styles, compensation, stock
arithmetic, saga timeouts + tombstones, idempotency, the lab's delivery guarantees, correlation ids.
```
python3 scripts/smoke-test.py     # ... ALL PASSED   (single broker and cluster)
```

---

## 9. Bugs found while building this (worth understanding)

1. **Lost update.** Orchestration and choreography consumers ran in parallel threads, both read `stock=100` and both wrote `98`. Fix: `@Version` optimistic locking on `Product`. The losing transaction fails and the Kafka error handler **retries** it (`[RETRY] … StaleStateException` in the log). Kafka orders messages per partition, but your DB still sees concurrent writers.
2. **Publishing before commit.** Inventory replied before the order row was committed, so the orchestrator didn't find the order. Fix: `MessagePublisher` sends in `afterCommit()`.
3. **Cross-topic ordering.** In choreography, `PAYMENT_COMPLETED` (payment.events) can be consumed before `INVENTORY_RESERVED` (inventory.events). Ordering is per **partition**, never across topics, so the handler accepts both orders.
4. **DLT publishing failed** (serializer misconfigured), so the poison record was retried forever. Spring won't commit past a record it couldn't park, so nothing is lost, but the partition is blocked. Watch your DLQ path!
5. **Aborted transaction invisible to read_uncommitted.** The output record was still in the producer's buffer when the transaction aborted, so it never reached the broker. Calling `.get()` before the simulated crash made the "aborted but in the log" case visible.
6. **Choreography cross-talk.** `order.events` carries `ORDER_CANCELLED` for orchestrated sagas too; choreography participants compensated those a second time. Fix: participants check `mode`.
7. **Compensation can arrive before the step.** A late `RESERVE`/`PROCESS_PAYMENT` after a timeout would have reserved/charged a cancelled order. Fix: tombstones (8.2).
8. **Endless re-drive.** Running the Bruno collection twice re-drove a stale dead letter whose cause was no longer protected (the second `Setup` wiped its tombstone). It failed again, landed back in the DLT *while the re-drive was still draining it*, and was re-driven again, about 1000 copies in a few minutes. Fix: a re-drive handles only what was in the DLT when it started (a snapshot of the end offsets) and commits exactly what it moved. A message that still fails simply waits in the DLT for the next call.
9. **Reset endpoint broke after adding `@Version`.** `POST /inventory/reset` saved fresh `Product` objects; with a version field Spring Data treats those as new rows and INSERTs them (duplicate key). Only the very first seeding ever worked. Fix: update the existing rows. It went unnoticed because nothing exercised reset twice until the Bruno collection did.

---

## 10. What is still left out

* **Schema registry / Avro.** One flat JSON `SagaMessage` keeps it readable. Real systems version event schemas
  (Avro/Protobuf + Confluent/Apicurio registry) so producers and consumers can evolve independently.
* **Security.** No TLS/SASL on Kafka, no auth on the REST APIs, plain-text DB passwords.
* **Debezium CDC** instead of the polling outbox relay; **distributed tracing** instead of MDC correlation.
* **JUnit/Testcontainers tests** per service. The smoke test covers behaviour end to end, not units.
* **Rack awareness, rolling upgrades, monitoring/alerting** on consumer lag and DLT size.

---

## 11. Handy commands

(On the cluster use `poc-kafka-1` and `--bootstrap-server localhost:29092` inside the container.)


```bash
K=/opt/kafka/bin
docker exec poc-kafka $K/kafka-topics.sh --bootstrap-server localhost:9092 --describe --topic order.events
docker exec poc-kafka $K/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --list
docker exec poc-kafka $K/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --describe --group notification-email
docker exec poc-kafka $K/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic order.events \
     --from-beginning --property print.key=true --property print.partition=true --property print.offset=true
docker exec -it poc-redis redis-cli keys 'processed:*'
docker exec -it poc-postgres psql -U poc -d orders_db -c 'select id,mode,status,failure_reason from orders'
docker exec -it poc-postgres psql -U poc -d orders_db -c 'select id,topic,created_at,sent_at from outbox order by id desc limit 10'
docker exec -it poc-postgres psql -U poc -d payment_db -c 'select order_id,status,reason from payment'
```
