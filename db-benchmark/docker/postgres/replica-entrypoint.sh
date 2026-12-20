#!/bin/sh
# Hot standby: clone the primary with pg_basebackup (creating a replication slot), then stream WAL from it.
# application_name is what synchronous_standby_names on the primary refers to (replica1, replica2).
set -e
mkdir -p "$PGDATA"
chown postgres:postgres "$PGDATA"
chmod 700 "$PGDATA"
if [ ! -s "$PGDATA/PG_VERSION" ]; then
  until gosu postgres env PGPASSWORD=repl pg_basebackup -h "$PRIMARY_HOST" -U repl -D "$PGDATA" \
        -X stream -R -C -S "$REPLICA_NAME"; do
    echo "waiting for primary $PRIMARY_HOST"; rm -rf "${PGDATA:?}"/*
    # A failed attempt may already have created the slot; -C would then fail forever with "slot already exists".
    PGPASSWORD=repl psql "host=$PRIMARY_HOST user=repl replication=true" -qc "DROP_REPLICATION_SLOT $REPLICA_NAME" \
      >/dev/null 2>&1 || true
    sleep 2
  done
  echo "primary_conninfo = 'host=$PRIMARY_HOST user=repl password=repl application_name=$REPLICA_NAME'" \
    >> "$PGDATA/postgresql.auto.conf"
fi
exec gosu postgres postgres -c shared_buffers=512MB -c effective_cache_size=1536MB
