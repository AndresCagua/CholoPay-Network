#!/bin/sh
set -eu
: "${PGHOST:=webhook-db}"
: "${PGPORT:=5432}"
: "${PGUSER:=cholopay}"
: "${PGDATABASE:=cholopay_webhooks}"
: "${PGPASSWORD:=cholopay_local_only}"
export PGHOST PGPORT PGUSER PGDATABASE PGPASSWORD
until pg_isready -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d "$PGDATABASE"; do sleep 1; done
for migration in /migrations/V1__webhooks_durables.sql /migrations/V2__webhooks_durable_hardening.sql /migrations/V3__webhooks_migration_registry.sql; do
  psql -v ON_ERROR_STOP=1 -f "$migration"
done
