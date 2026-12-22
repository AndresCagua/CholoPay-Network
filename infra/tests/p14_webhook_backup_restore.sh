#!/bin/sh
set -eu
: "${COMPOSE_FILE:=infra/compose.yaml}"
: "${BACKUP_DIR:=/tmp/cholopay-p14-backup}"
export COMPOSE_PROFILES=acceptance
export OPERATOR_CONSOLE_TOKEN="${OPERATOR_CONSOLE_TOKEN:-local}"
export CHOLONET_HMAC_SECRET="${CHOLONET_HMAC_SECRET:-local}"
export RATE_LIMIT_MAX_REQUESTS="${RATE_LIMIT_MAX_REQUESTS:-20}"
RUN_ID="p14-$(date +%s)-$$"
TARGET_DATABASE="webhook_restore_check_${RUN_ID}"
rm -rf "$BACKUP_DIR"
mkdir -p "$BACKUP_DIR"

compose() { docker compose -f "$COMPOSE_FILE" "$@"; }
psql_db() { compose run --rm --entrypoint psql webhook-backup -v ON_ERROR_STOP=1 "$@"; }
cleanup() {
  compose run --rm --entrypoint dropdb webhook-backup --if-exists "$TARGET_DATABASE" >/dev/null 2>&1 || true
  rm -rf "$BACKUP_DIR"
}
trap cleanup EXIT

compose up -d webhook-db webhook-migrator
compose run --rm webhook-migrator
compose stop webhook-worker >/dev/null 2>&1 || true
psql_db -d "${PGDATABASE:-cholopay_webhooks}" <<SQL
INSERT INTO webhook_endpoints(id,url,secret) VALUES ('$RUN_ID','https://synthetic.invalid/p14','secret-p14');
INSERT INTO webhook_deliveries(endpoint_id,event_id,event,outcome,status,attempt,max_attempts) VALUES ('$RUN_ID','$RUN_ID', '{"id":"$RUN_ID"}', 'fail', 'dead_lettered', 3, 3);
INSERT INTO webhook_delivery_attempts(delivery_id,attempt,result) SELECT id,1,'failure' FROM webhook_deliveries WHERE event_id='$RUN_ID';
INSERT INTO webhook_delivery_audit(delivery_id,to_status,attempt,reason) SELECT id,'dead_lettered',3,'p14 synthetic' FROM webhook_deliveries WHERE event_id='$RUN_ID';
INSERT INTO webhook_idempotency(scope,idempotency_key,request_hash,response_status,response_body) VALUES ('$RUN_ID','$RUN_ID','hash-p14',202,'{"id":"p14"}');
INSERT INTO webhook_replayed_signatures(endpoint_id,replay_key) VALUES ('$RUN_ID','$RUN_ID');
INSERT INTO webhook_outbox(delivery_id,status,locked_at,locked_by,lease_token) SELECT id,'processing',now()-interval '10 seconds','worker-a','old-token' FROM webhook_deliveries WHERE event_id='$RUN_ID';
INSERT INTO webhook_dlq(delivery_id,reason) SELECT id,'p14 synthetic' FROM webhook_deliveries WHERE event_id='$RUN_ID';
SQL

export BACKUP_PATH=/backups/webhook-db.dump
compose run --rm -e BACKUP_PATH="$BACKUP_PATH" -v "$BACKUP_DIR:/backups" webhook-backup
cp "$BACKUP_DIR/webhook-db.dump.sha256" "$BACKUP_DIR/original.sha256"
compose run --rm -e BACKUP_PATH="$BACKUP_PATH" -e TARGET_DATABASE="$TARGET_DATABASE" -v "$BACKUP_DIR:/backups" webhook-restore
restored_count=$(psql_db -d "$TARGET_DATABASE" -Atc "SELECT count(*) FROM webhook_endpoints WHERE id='$RUN_ID'; SELECT count(*) FROM webhook_delivery_attempts a JOIN webhook_deliveries d ON d.id=a.delivery_id WHERE d.event_id='$RUN_ID'; SELECT count(*) FROM webhook_dlq q JOIN webhook_deliveries d ON d.id=q.delivery_id WHERE d.event_id='$RUN_ID';")
expected_count=$(printf '1\n1\n1')
test "$restored_count" = "$expected_count"

cp "$BACKUP_DIR/webhook-db.dump" "$BACKUP_DIR/corrupt.dump"
checksum=$(sha256sum "$BACKUP_DIR/corrupt.dump" | awk '{print $1}')
printf '%s  /backups/corrupt.dump\n' "$checksum" > "$BACKUP_DIR/corrupt.dump.sha256"
printf 'corrupt\n' >> "$BACKUP_DIR/corrupt.dump"
before=$(psql_db -d "$TARGET_DATABASE" -Atc 'SELECT count(*) FROM webhook_endpoints;')
if compose run --rm -e BACKUP_PATH=/backups/corrupt.dump -e TARGET_DATABASE="$TARGET_DATABASE" -v "$BACKUP_DIR:/backups" webhook-restore; then
  echo 'P14 expected corrupt backup rejection' >&2
  exit 1
fi
after=$(psql_db -d "$TARGET_DATABASE" -Atc 'SELECT count(*) FROM webhook_endpoints;')
test "$before" = "$after"

compose up -d webhook-worker
psql_db -d "${PGDATABASE:-cholopay_webhooks}" <<SQL
INSERT INTO webhook_endpoints(id,url,secret) VALUES ('$RUN_ID-worker','https://synthetic.invalid/p14-worker','secret-p14-worker');
INSERT INTO webhook_deliveries(endpoint_id,event_id,event,outcome,status,attempt,max_attempts) VALUES ('$RUN_ID-worker','$RUN_ID-worker','{"id":"$RUN_ID-worker"}','success','pending',0,3);
INSERT INTO webhook_outbox(delivery_id,status) SELECT id,'pending' FROM webhook_deliveries WHERE event_id='$RUN_ID-worker';
SQL
worker_deadline=$(( $(date +%s) + 20 ))
while [ "$(date +%s)" -lt "$worker_deadline" ]; do
  status=$(psql_db -d "${PGDATABASE:-cholopay_webhooks}" -Atc "SELECT status FROM webhook_deliveries WHERE event_id='$RUN_ID-worker';")
  [ "$status" = delivered ] && break
  sleep 1
done
test "${status:-}" = delivered
stale_update=$(psql_db -d "${PGDATABASE:-cholopay_webhooks}" -Atc "WITH updated AS (UPDATE webhook_outbox SET status='published' WHERE locked_by='worker-a' AND lease_token='old-token' AND delivery_id=(SELECT id FROM webhook_deliveries WHERE event_id='$RUN_ID') RETURNING 1) SELECT count(*) FROM updated;" || true)
test "${stale_update:-1}" = 0
printf '%s\n' 'P14 WEBHOOK BACKUP RESTORE PASS'
