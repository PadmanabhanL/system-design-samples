#!/bin/bash
# Creates every topic used by the PoC. All topics get 3 partitions so that
# partitioning / consumer-group behaviour is visible.
# Replication factor: 1 on the single broker, 3 on the cluster (env RF / MIN_ISR set by docker-compose.cluster.yml).
set -e
BS=${BOOTSTRAP:-kafka:29092}
RF=${RF:-1}
MIN_ISR=${MIN_ISR:-1}
KT=/opt/kafka/bin/kafka-topics.sh

create() {
  $KT --bootstrap-server $BS --create --if-not-exists --topic "$1" --partitions 3 \
      --replication-factor $RF --config min.insync.replicas=$MIN_ISR
}

# --- SAGA orchestration: point-to-point commands + one reply channel back to the orchestrator
for t in saga.inventory.commands saga.payment.commands saga.replies; do create $t; create $t.DLT; done

# --- SAGA choreography: each service publishes facts about itself ("events")
for t in order.events inventory.events payment.events; do create $t; create $t.DLT; done

# --- kafka-lab: delivery-guarantee experiments
for t in lab.events lab.output lab.partitioning; do create $t; done

echo "Topics (RF=$RF, min.insync.replicas=$MIN_ISR):"
$KT --bootstrap-server $BS --list
