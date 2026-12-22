#!/bin/sh
set -eu
: "${PGHOST:=webhook-db}"
: "${PGPORT:=5432}"
: "${PGUSER:=cholopay}"
: "${PGDATABASE:=cholopay_webhooks}"
: "${PGPASSWORD:=cholopay_local_only}"
: "${BACKUP_PATH:=/backups/webhook-db.dump}"
: "${TARGET_DATABASE:=webhook_verify_$$}"
export PGHOST PGPORT PGUSER PGDATABASE PGPASSWORD
cleanup() { dropdb --if-exists "$TARGET_DATABASE" >/dev/null 2>&1 || true; }
trap cleanup EXIT
sha256sum -c "$BACKUP_PATH.sha256"
createdb "$TARGET_DATABASE"
pg_restore --no-owner --dbname="$TARGET_DATABASE" "$BACKUP_PATH"
source_counts=$(psql -d "$PGDATABASE" -Atc "SELECT count(*) FROM webhook_endpoints; SELECT count(*) FROM webhook_deliveries; SELECT count(*) FROM webhook_delivery_attempts; SELECT count(*) FROM webhook_delivery_audit; SELECT count(*) FROM webhook_idempotency; SELECT count(*) FROM webhook_replayed_signatures; SELECT count(*) FROM webhook_outbox; SELECT count(*) FROM webhook_dlq;")
target_counts=$(psql -d "$TARGET_DATABASE" -Atc "SELECT count(*) FROM webhook_endpoints; SELECT count(*) FROM webhook_deliveries; SELECT count(*) FROM webhook_delivery_attempts; SELECT count(*) FROM webhook_delivery_audit; SELECT count(*) FROM webhook_idempotency; SELECT count(*) FROM webhook_replayed_signatures; SELECT count(*) FROM webhook_outbox; SELECT count(*) FROM webhook_dlq;")
test "$source_counts" = "$target_counts"
printf '%s\n' 'P15 BACKUP VERIFY PASS'
