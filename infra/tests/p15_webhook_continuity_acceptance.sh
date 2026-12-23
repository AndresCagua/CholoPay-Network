#!/bin/sh
set -eu
: "${COMPOSE_FILE:=infra/compose.yaml}"
: "${BACKUP_DIR:=/tmp/cholopay-p15-backup}"
export COMPOSE_PROFILES=acceptance
export OPERATOR_CONSOLE_TOKEN="${OPERATOR_CONSOLE_TOKEN:-local}"
export CHOLONET_HMAC_SECRET="${CHOLONET_HMAC_SECRET:-local}"
export RATE_LIMIT_MAX_REQUESTS="${RATE_LIMIT_MAX_REQUESTS:-20}"
compose() { docker compose -f "$COMPOSE_FILE" "$@"; }
worker_state_captured=0
worker_was_running=$(compose ps --status running -q webhook-worker)
worker_state_captured=1
recovery_fixture="p15-recovery-$(date +%s%N)-$$"
fixture_created=0
cleanup() {
  if [ "$worker_state_captured" -eq 1 ]; then
    compose stop webhook-worker >/dev/null 2>&1 || true
  fi
  if [ "$fixture_created" -eq 1 ]; then
    compose run --rm --entrypoint psql webhook-backup -v ON_ERROR_STOP=1 -d "${WEBHOOK_DB_NAME:-cholopay_webhooks}" -Atc "
      DELETE FROM webhook_outbox WHERE delivery_id IN (SELECT id FROM webhook_deliveries WHERE endpoint_id='$recovery_fixture');
      DELETE FROM webhook_deliveries WHERE endpoint_id='$recovery_fixture';
      DELETE FROM webhook_endpoints WHERE id='$recovery_fixture';
    " >/dev/null 2>&1 || true
  fi
  if [ "$worker_state_captured" -eq 1 ] && [ -n "$worker_was_running" ]; then compose start webhook-worker >/dev/null 2>&1; fi
  rm -rf "$BACKUP_DIR"
}
trap cleanup EXIT
mkdir -p "$BACKUP_DIR"
compose up -d webhook-db webhook-migrator
compose run --rm webhook-migrator
compose run --rm -e BACKUP_PATH=/backups/webhook-db.dump -v "$BACKUP_DIR:/backups" webhook-backup
compose run --rm -e BACKUP_PATH=/backups/webhook-db.dump -v "$BACKUP_DIR:/backups" webhook-backup-verify

# Freeze the worker so the acceptance fixture proves recovery of a genuinely expired lease.
compose stop webhook-worker >/dev/null 2>&1 || true
created_endpoint=$(compose run --rm --entrypoint psql webhook-backup -v ON_ERROR_STOP=1 -q -d "${WEBHOOK_DB_NAME:-cholopay_webhooks}" -Atc "INSERT INTO webhook_endpoints(id,url,secret) VALUES ('$recovery_fixture','http://recovery.invalid','p15') ON CONFLICT DO NOTHING RETURNING id;" | tail -n 1)
test "$created_endpoint" = "$recovery_fixture"
fixture_created=1
compose run --rm --entrypoint psql webhook-backup -v ON_ERROR_STOP=1 -d "${WEBHOOK_DB_NAME:-cholopay_webhooks}" -Atc "
  INSERT INTO webhook_deliveries(endpoint_id,event_id,event,outcome,status) VALUES
    ('$recovery_fixture','$recovery_fixture-expired','{}','success','pending'),
    ('$recovery_fixture','$recovery_fixture-excluded','{}','success','pending'),
    ('$recovery_fixture','$recovery_fixture-rejected','{}','success','pending');
  INSERT INTO webhook_outbox(delivery_id,status,locked_at,locked_by,lease_token)
    SELECT id,'processing',now() - interval '1 hour','p15-old-worker','p15-expired-token'
      FROM webhook_deliveries WHERE event_id='$recovery_fixture-expired';
  INSERT INTO webhook_outbox(delivery_id,status,locked_at,locked_by,lease_token)
    SELECT id,'processing',now(),'p15-current-worker','p15-current-token'
      FROM webhook_deliveries WHERE event_id='$recovery_fixture-excluded';
  INSERT INTO webhook_outbox(delivery_id,status,locked_at,locked_by,lease_token)
    SELECT id,'processing',now() - interval '1 hour','p15-no-token',NULL
      FROM webhook_deliveries WHERE event_id='$recovery_fixture-rejected';
"
recover_output=$(compose run --rm -e LEASE_TIMEOUT_SECONDS=5 webhook-recover)
printf '%s\n' "$recover_output" | grep -Eq 'recovered[^0-9]*[1-9]'
printf '%s\n' "$recover_output" | grep -Eq 'rejected[^0-9]*[1-9]'
printf '%s\n' "$recover_output" | grep -Eq 'pending[^0-9]*[0-9]'
# The non-expired lease is excluded and must retain its fencing fields.
compose run --rm --entrypoint psql webhook-backup -v ON_ERROR_STOP=1 -d "${WEBHOOK_DB_NAME:-cholopay_webhooks}" -Atc "SELECT locked_by || ':' || lease_token FROM webhook_outbox o JOIN webhook_deliveries d ON d.id=o.delivery_id WHERE d.event_id='$recovery_fixture-excluded';" | grep -qx 'p15-current-worker:p15-current-token'
printf '%s\n' 'P15 WORKER RECOVERY PASS'

compose up -d gateway webhook-worker
# Check real service readiness, worker liveness, and a status-labelled metric rather than a raw row count.
compose exec -T gateway wget -qO- http://127.0.0.1:8090/health/ready >/dev/null
compose exec -T gateway wget -qO- http://127.0.0.1:8090/health/live >/dev/null
compose ps --status running -q webhook-worker | grep -q .
metrics=$(compose run --rm --entrypoint psql webhook-backup -v ON_ERROR_STOP=1 -d "${WEBHOOK_DB_NAME:-cholopay_webhooks}" -Atc "SELECT status || '=' || count(*) FROM webhook_outbox GROUP BY status ORDER BY status;")
printf '%s\n' "$metrics" | grep -Eq '^(pending|processing|published|failed)=[0-9]+$'
printf '%s\n' 'P15 OBSERVABILITY PASS'

sh "$(dirname "$0")/p14_webhook_backup_restore.sh"
printf '%s\n' 'P14 WEBHOOK BACKUP RESTORE PASS'
printf '%s\n' 'P15 WEBHOOK CONTINUITY PASS'
