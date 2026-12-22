#!/bin/sh
set -eu
COMPOSE_FILE="${COMPOSE_FILE:-infra/compose.yaml}"
export OPERATOR_CONSOLE_TOKEN="${OPERATOR_CONSOLE_TOKEN:-local}"
export CHOLONET_HMAC_SECRET="${CHOLONET_HMAC_SECRET:-local}"
export RATE_LIMIT_MAX_REQUESTS="${RATE_LIMIT_MAX_REQUESTS:-20}"
cleanup() {
  docker compose -f "$COMPOSE_FILE" stop webhook-worker gateway webhook-db >/dev/null 2>&1 || true
}
trap cleanup EXIT

docker compose -f "$COMPOSE_FILE" up -d --build webhook-db
docker compose -f "$COMPOSE_FILE" run --rm webhook-migrator
docker compose -f "$COMPOSE_FILE" up -d --build gateway webhook-worker
for service in p9-webhook-durable p11-webhook-concurrency p12-webhook-operations p13-webhook-integral; do
  docker compose -f "$COMPOSE_FILE" --profile acceptance run --rm "$service"
done
sh infra/tests/p10_traceability_check.sh
