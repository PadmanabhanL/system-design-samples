#!/bin/sh
# Runs once at first start of the primary (docker-entrypoint-initdb.d): a role and pg_hba rule for streaming replication.
psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "CREATE ROLE repl WITH REPLICATION LOGIN PASSWORD 'repl'"
echo "host replication repl all scram-sha-256" >> "$PGDATA/pg_hba.conf"
