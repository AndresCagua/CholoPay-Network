#!/bin/sh
set -eu

ROOT=$(CDPATH='' cd -- "$(dirname -- "$0")/../.." && pwd)
cd "$ROOT"
export CHOLONET_HMAC_SECRET="${CHOLONET_HMAC_SECRET:-p22-local-test-only}"
PROJECT="cholopay-p22-ui-$$"

compose() {
  docker compose -p "$PROJECT" --env-file infra/config.env.template -f infra/compose.yaml -f infra/compose.ui.yaml "$@"
}

diagnose_failure() {
  echo "P22 UI acceptance diagnostics: Compose status" >&2
  compose --profile ui --profile ui-test ps --all >&2 || true
  for service in bank-costa-web bank-sierra-web bank-oriente-web; do
    id=$(compose --profile ui --profile ui-test ps --all -q "$service" 2>/dev/null || true)
    if [ -n "$id" ]; then docker inspect --format '{{.Name}} {{json .State.Health}}' "$id" >&2 || true; fi
  done
  compose --profile ui --profile ui-test logs --tail=60 bank-costa-web bank-sierra-web bank-oriente-web >&2 || true
}

cleanup() {
  status=$?
  trap - EXIT
  if [ "$status" -ne 0 ]; then diagnose_failure; fi
  compose --profile ui --profile ui-test down -v --remove-orphans >/dev/null 2>&1 || true
  exit "$status"
}
trap cleanup EXIT

BASE_CONFIG=$(docker compose -p "$PROJECT" --env-file infra/config.env.template -f infra/compose.yaml config)
if printf '%s\n' "$BASE_CONFIG" | grep -q 'published:'; then
  echo "P22 UI acceptance: base Compose unexpectedly publishes a port" >&2
  exit 1
fi

UI_CONFIG=$(compose --profile ui config)
LOOPBACK_BINDINGS=$(printf '%s\n' "$UI_CONFIG" | grep -c 'host_ip: 127.0.0.1' || true)
if [ "$LOOPBACK_BINDINGS" -ne 3 ]; then
  echo "P22 UI acceptance: expected exactly three loopback-only UI bindings, found $LOOPBACK_BINDINGS" >&2
  exit 1
fi
if printf '%s\n' "$UI_CONFIG" | grep -Eq 'host_ip: (0\.0\.0\.0|::)'; then
  echo "P22 UI acceptance: a UI binding is not loopback-only" >&2
  exit 1
fi

compose --profile ui --profile ui-test up -d --build bank-costa-web bank-sierra-web bank-oriente-web
compose --profile ui --profile ui-test run --rm p22-ui-acceptance
