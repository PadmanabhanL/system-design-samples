#!/usr/bin/env bash
# Starts infra (docker) + all 5 Spring Boot apps in the background. Logs go to ./logs/<service>.log
#   ./scripts/start-all.sh            # everything
#   ./scripts/start-all.sh order-service payment-service   # just these apps (infra is always started)
#   CLUSTER=1 ./scripts/start-all.sh  # 3-broker Kafka cluster instead of 1 broker (stop-all.sh --wipe before switching)
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p logs

COMPOSE_FILE=docker-compose.yml
[ "${CLUSTER:-0}" = "1" ] && COMPOSE_FILE=docker-compose.cluster.yml
echo "$COMPOSE_FILE" > logs/.compose-file
DC="docker compose -f $COMPOSE_FILE"

echo ">> starting infra from $COMPOSE_FILE"
$DC up -d --wait $($DC config --services | grep -v kafka-init)
$DC up kafka-init >/dev/null 2>&1 || true   # create topics (idempotent)

echo ">> building"
mvn -q install -DskipTests

APPS=("$@")
[ ${#APPS[@]} -eq 0 ] && APPS=(order-service inventory-service payment-service notification-service kafka-lab)

for app in "${APPS[@]}"; do
  jar=$(ls "$app"/target/"$app"-*.jar | grep -v original | head -1)
  echo ">> starting $app  (log: logs/$app.log)"
  nohup java -jar "$jar" > "logs/$app.log" 2>&1 &
  echo $! > "logs/$app.pid"
done

echo ">> waiting for apps to come up..."
for app in "${APPS[@]}"; do
  for _ in $(seq 1 60); do
    grep -q "Started .*Application" "logs/$app.log" 2>/dev/null && { echo "   $app UP"; break; }
    sleep 1
  done
done
echo ">> done. Kafka UI: http://localhost:8090   |   tail -f logs/*.log"
