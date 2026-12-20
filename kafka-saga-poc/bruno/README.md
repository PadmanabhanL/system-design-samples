# Bruno collection - Kafka + SAGA PoC

Step-by-step requests for every flow in the PoC. Each request has a **Docs** tab (what happens, what to look for in the
logs) and **assertions**, so a green run means the behaviour really happened.

## Use it

1. Start the system: `./scripts/start-all.sh` (from `kafka-saga-poc/`).
2. In Bruno: **Open Collection** -> select this `bruno/` folder -> choose environment **local** (top right).
3. Run folders **top to bottom**, one request at a time (to follow along) or right-click a folder / the collection -> **Run**.
   Start with `00 Setup`: it resets the stock and later folders assert absolute numbers.

CLI (headless):

```bash
cd bruno
npx @usebruno/cli run --env local                           # whole collection, about 3 minutes
npx @usebruno/cli run "01 SAGA Orchestration" --env local   # one folder
```

## Folders

| Folder | Flow |
|---|---|
| 00 Setup | reset stock (P1=100, P2=5, P3=0), health checks |
| 01 SAGA Orchestration | create -> reserve -> pay -> confirm; out of stock; payment declined + compensation |
| 02 SAGA Choreography | same three scenarios, driven by events instead of commands |
| 03 Idempotency | duplicate messages: Redis (notification), DB table (inventory), business key (payment) |
| 04 Retry and DLQ | flaky / poison / invalid customers, dead letters, fix, re-drive |
| 05 Saga Timeout | a saga that never gets a reply is cancelled and compensated (about 1 minute) |
| 06 Delivery Guarantees | at-most-once vs at-least-once vs idempotent vs exactly-once, partitioning, offsets, replay |
| 07 Observe | read-only dashboards |

Requests marked "(waits Ns)" sleep on purpose: Kafka is asynchronous and the saga needs a moment to finish.
Order ids are passed between requests with collection variables (`orchHappyId`, `poisonId`, ...).

## Not in Bruno (needs a shell)

Stopping Kafka to watch the outbox, `kill -9` of a consumer, malformed JSON, and killing brokers of the 3-broker cluster:
see the main README, sections 4, 5 and 8.

## Notes

* Ports: order 8081, inventory 8082, payment 8083, notification 8084, kafka-lab 8085 (see `environments/local.bru`).
* The whole collection can be run repeatedly (verified: two consecutive runs, 99/99 tests each). `00 Setup` resets the stock.
  Running folders 01-02 on their own without it can fail the absolute stock checks.
* Re-driving dead letters left over from an earlier run is expected to put them back in the DLT if their cause is no longer
  covered (for example after a stock reset): a message that still fails just waits in the DLT again.
