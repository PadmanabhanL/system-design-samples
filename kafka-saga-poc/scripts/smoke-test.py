#!/usr/bin/env python3
"""
End-to-end smoke test against the RUNNING system (./scripts/start-all.sh first).
Standard library only.   Usage:  python3 scripts/smoke-test.py

Checks the business outcomes, not the implementation:
  sagas (both styles) . compensation . stock arithmetic . saga timeout . idempotency
  . delivery guarantees in the lab . correlation ids in the logs
"""
import json, os, sys, time, urllib.request

ORDER, INV, PAY, NOTIF, LAB = (f"http://localhost:{p}" for p in (8081, 8082, 8083, 8084, 8085))
LOGS = os.path.join(os.path.dirname(__file__), "..", "logs")
failures = []


def call(method, url, body=None):
    req = urllib.request.Request(url, method=method, data=json.dumps(body).encode() if body else None,
                                 headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=30) as r:
        raw = r.read()
        return json.loads(raw) if raw else None


def check(name, ok, detail=""):
    print(("  PASS  " if ok else "  FAIL  ") + name + ("" if ok else f"   <-- {detail}"))
    if not ok:
        failures.append(name)


def create(mode, **kw):
    body = {"customerId": "smoke", "productId": "P1", "quantity": 1, "amount": 10, "mode": mode, **kw}
    return call("POST", f"{ORDER}/orders", body)["id"]


def wait_status(order_id, final=("CONFIRMED", "CANCELLED"), timeout=30):
    deadline = time.time() + timeout
    while time.time() < deadline:
        o = call("GET", f"{ORDER}/orders/{order_id}")["order"]
        if o["status"] in final:
            return o
        time.sleep(0.5)
    return call("GET", f"{ORDER}/orders/{order_id}")["order"]


def stock():
    return {p["id"]: p["stock"] for p in call("GET", f"{INV}/inventory")["products"]}


print("== SAGA outcomes")
before = stock()
ids = {}
for mode in ("ORCHESTRATION", "CHOREOGRAPHY"):
    ids[mode] = (create(mode, quantity=2, amount=200),           # happy
                 create(mode, productId="P3"),                   # out of stock
                 create(mode, productId="P2", amount=5000))      # payment declined -> compensation
for mode, (ok, oos, declined) in ids.items():
    o = wait_status(ok);       check(f"{mode}: happy path CONFIRMED", o["status"] == "CONFIRMED", o)
    o = wait_status(oos);      check(f"{mode}: out of stock CANCELLED", o["status"] == "CANCELLED" and "stock" in (o["failureReason"] or ""), o)
    o = wait_status(declined); check(f"{mode}: payment declined CANCELLED", o["status"] == "CANCELLED" and "declined" in (o["failureReason"] or ""), o)
time.sleep(3)  # let choreography compensations finish
after = stock()
check("stock P1 -4 (two happy orders of 2)", after["P1"] - before["P1"] == -4, (before, after))
check("stock P2 unchanged (reservations released)", after["P2"] == before["P2"], (before, after))

print("== SAGA timeout (quantity 0 -> inventory rejects -> DLT -> no reply ever)")
stuck = [create(m, quantity=0) for m in ("ORCHESTRATION", "CHOREOGRAPHY")]
for oid in stuck:
    o = wait_status(oid, final=("CANCELLED",), timeout=75)
    check(f"order {oid} ({o['mode']}) cancelled by timeout", o["status"] == "CANCELLED" and "timed out" in (o["failureReason"] or ""), o)
time.sleep(3)
pays = {p["orderId"]: p["status"] for p in call("GET", f"{PAY}/payments")}
check("timed-out orders have CANCELLED payment tombstones", all(pays.get(i) == "CANCELLED" for i in stuck), pays)

print("== Idempotency (same messageId sent 3 more times)")
happy = ids["ORCHESTRATION"][0]
count = lambda: sum(f"#{happy} " in n for n in call("GET", f"{NOTIF}/notifications"))
n_before = count()
call("POST", f"{ORDER}/debug/orders/{happy}/resend/ORDER_CONFIRMED?times=3")
call("POST", f"{ORDER}/debug/orders/{happy}/resend/PROCESS_PAYMENT?times=2")
time.sleep(4)
check("no extra email/sms for duplicates", count() == n_before == 2, (n_before, count()))
check("payment not duplicated", sum(p["orderId"] == happy for p in call("GET", f"{PAY}/payments")) == 1)

print("== Delivery guarantees (kafka-lab, 5 messages, first attempt of each 'crashes')")
call("POST", f"{LAB}/lab/reset")
call("POST", f"{LAB}/lab/produce?count=5&instruction=fail-once")
time.sleep(8)
s = {c["consumer"]: c for c in call("GET", f"{LAB}/lab/stats")["consumers"]}
check("at-most-once LOST 5", s["at-most-once"]["LOST(produced-distinct)"] == 5, s["at-most-once"])
check("at-least-once DUPLICATED 5", s["at-least-once"]["DUPLICATES"] == 5, s["at-least-once"])
check("idempotent: 5 exactly", s["idempotent"]["sideEffects"] == 5, s["idempotent"])
check("exactly-once (read_committed): 5 exactly", s["output-read-committed"]["sideEffects"] == 5, s["output-read-committed"])
check("read_uncommitted sees the 5 aborted copies", s["output-read-uncommitted"]["DUPLICATES"] == 5, s["output-read-uncommitted"])

print("== Correlation id in logs")
with open(os.path.join(LOGS, "inventory-service.log")) as f:
    check(f"inventory log lines tagged [order={happy}]", f"[order={happy}]" in f.read())

print()
print("ALL PASSED" if not failures else f"{len(failures)} FAILED: {failures}")
sys.exit(1 if failures else 0)
