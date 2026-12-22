#!/bin/sh
set -eu
: "${PGHOST:=webhook-db}"
: "${PGPORT:=5432}"
: "${PGUSER:=cholopay}"
: "${PGDATABASE:=cholopay_webhooks}"
: "${PGPASSWORD:=cholopay_local_only}"
: "${BACKUP_PATH:=/backups/webhook-db.dump}"
: "${TARGET_DATABASE:=webhook_restore_check}"
export PGHOST PGPORT PGUSER PGDATABASE PGPASSWORD
sha256sum -c "$BACKUP_PATH.sha256"
createdb "$TARGET_DATABASE" 2>/dev/null || true
pg_restore --no-owner --dbname="$TARGET_DATABASE" "$BACKUP_PATH"
printf '%s\n' "$TARGET_DATABASE"
