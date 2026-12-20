#!/usr/bin/env bash
# Stops the Spring Boot apps. Add --infra to also stop docker, --wipe to also delete all data.
cd "$(dirname "$0")/.."
for f in logs/*.pid; do
  [ -f "$f" ] || continue
  pid=$(cat "$f"); kill "$pid" 2>/dev/null && echo "stopped $(basename "$f" .pid) ($pid)"; rm -f "$f"
done
DC="docker compose -f $(cat logs/.compose-file 2>/dev/null || echo docker-compose.yml)"
case "${1:-}" in
  --infra) $DC stop ;;
  --wipe)  $DC down -v --remove-orphans ;;
esac
