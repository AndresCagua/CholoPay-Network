#!/bin/sh
set -eu
: "${COMPOSE_FILE:=infra/compose.yaml}"
: "${BACKUP_DIR:=/tmp/cholopay-p15-backup}"
export COMPOSE_PROFILES=acceptance
export OPERATOR_CONSOLE_TOKEN="${OPERATOR_CONSOLE_TOKEN:-local}"
export CHOLONET_HMAC_SECRET="${CHOLONET_HMAC_SECRET:-local}"
export RATE_LIMIT_MAX_REQUESTS="${RATE_LIMIT_MAX_REQUESTS:-20}"
compose() { docker compose -f "$COMPOSE_FILE" "$@"; }
cleanup() { compose stop webhook-worker >/dev/null 2>&1 || true; rm -rf "$BACKUP_DIR"; }
trap cleanup EXIT
mkdir -p "$BACKUP_DIR"
compose up -d webhook-db webhook-migrator
compose run --rm webhook-migrator
compose run --rm -e BACKUP_PATH=/backups/webhook-db.dump -v "$BACKUP_DIR:/backups" webhook-backup
compose run --rm -e BACKUP_PATH=/backups/webhook-db.dump -v "$BACKUP_DIR:/backups" webhook-backup-verify
recover_output=$(compose run --rm webhook-recover)
printf '%s\n' "$recover_output" | grep -q 'recovered'
printf '%s\n' 'P15 WORKER RECOVERY PASS'
compose up -d webhook-worker
compose run --rm --entrypoint psql webhook-backup -v ON_ERROR_STOP=1 -d "${WEBHOOK_DB_NAME:-cholopay_webhooks}" -Atc "SELECT count(*) FROM webhook_outbox;" | grep -Eq '^[0-9]+$'
printf '%s\n' 'P15 OBSERVABILITY PASS'
sh "$(dirname "$0")/p14_webhook_backup_restore.sh"
printf '%s\n' 'P14 WEBHOOK BACKUP RESTORE PASS'
printf '%s\n' 'P15 WEBHOOK CONTINUITY PASS'
