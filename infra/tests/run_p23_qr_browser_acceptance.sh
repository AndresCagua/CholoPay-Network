#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$ROOT"
: "${OPERATOR_CONSOLE_TOKEN:=local-test-only}"
: "${CHOLONET_HMAC_SECRET:=local-test-only}"
: "${P23_QR_TEST_DIRECTORY_PORT_TOKEN:=p23-qr-browser-directory-local-only}"
: "${P23_QR_TEST_DEFAULT_SUBNET:=10.255.30.0/24}"
: "${P23_QR_TEST_INTERNAL_SUBNET:=10.255.31.0/24}"
export OPERATOR_CONSOLE_TOKEN CHOLONET_HMAC_SECRET
export DIRECTORY_PORT_TOKEN="$P23_QR_TEST_DIRECTORY_PORT_TOKEN"
export P22_TEST_DEFAULT_SUBNET="$P23_QR_TEST_DEFAULT_SUBNET"
export P22_TEST_INTERNAL_SUBNET="$P23_QR_TEST_INTERNAL_SUBNET"
PROJECT="p23-qr-ui-$(date +%s)-$$"
COMPOSE=(docker compose -p "$PROJECT" --profile ui --profile qr-ui-test \
  -f infra/compose.yaml \
  -f infra/compose.ui.yaml \
  -f infra/compose.p23-qr-browser.yaml \
  -f infra/compose.p22-test-network.yaml)

cleanup() {
  "${COMPOSE[@]}" down --volumes --remove-orphans >/dev/null 2>&1 || true
}
trap cleanup EXIT INT TERM

"${COMPOSE[@]}" up --build --abort-on-container-exit \
  --exit-code-from p23-qr-browser-acceptance p23-qr-browser-acceptance
