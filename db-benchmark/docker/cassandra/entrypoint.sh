#!/bin/sh
# Commit-log sync mode is static config in Cassandra, so durability is applied when the container starts.
set -e
CONF=/etc/cassandra/cassandra.yaml
# DROP TABLE would otherwise snapshot the data on every run and fill the disk.
sed -i 's/^auto_snapshot: true/auto_snapshot: false/' "$CONF"
if [ "$BENCH_DURABILITY" = "strict" ]; then
  # batch = fsync the commit log before acknowledging; the periodic interval must then be absent.
  sed -i -e 's/^commitlog_sync: periodic/commitlog_sync: batch/' -e '/^commitlog_sync_period:/d' "$CONF"
fi
exec docker-entrypoint.sh cassandra -f
