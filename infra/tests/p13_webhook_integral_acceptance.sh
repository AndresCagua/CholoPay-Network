#!/bin/sh
set -eu
: "${COMPOSE_FILE:=infra/compose.yaml}"
OPERATOR_CONSOLE_TOKEN="${OPERATOR_CONSOLE_TOKEN:-local}" \
CHOLONET_HMAC_SECRET="${CHOLONET_HMAC_SECRET:-local}" \
RATE_LIMIT_MAX_REQUESTS="${RATE_LIMIT_MAX_REQUESTS:-20}" \
docker compose -f "$COMPOSE_FILE" --profile acceptance up --build --abort-on-container-exit \
  p9-webhook-durable p11-webhook-concurrency p12-webhook-operations p13-webhook-integral
