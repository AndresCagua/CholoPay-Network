#!/bin/sh
# Docker-only P10 documentation/traceability validation.
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
CONFIG=$(mktemp)
trap 'rm -f "$CONFIG"' EXIT

cd "$ROOT"
CHOLONET_HMAC_SECRET=local-test-only \
SIERRA_CHOLONET_HMAC_SECRET=sierra-local-test-only \
ORIENTE_CHOLONET_HMAC_SECRET=oriente-local-test-only \
docker compose --env-file infra/config.env.template -f infra/compose.yaml config >"$CONFIG"
docker run --rm \
  -v "$ROOT:/repo:ro" \
  -v "$CONFIG:/tmp/compose-config.yaml:ro" \
  -w /repo \
  python:3.12-slim \
  sh -ec '
    export PYTHONDONTWRITEBYTECODE=1
    PIP_ROOT_USER_ACTION=ignore python -m pip install --disable-pip-version-check --no-cache-dir -r infra/tests/openapi-requirements.txt
    status=0
    python infra/tests/p10_traceability_check.py --compose-config /tmp/compose-config.yaml || status=1
    python -m unittest discover -s infra/tests -p test_openapi_contract_check.py -v || status=1
    python infra/tests/test_bank_openapi.py || status=1
    python infra/tests/openapi_contract_check.py || status=1
    exit "$status"
  '
