#!/bin/sh
set -eu
: "${OPERATOR_CONSOLE_TOKEN:=local}"
: "${CHOLONET_HMAC_SECRET:=local}"
: "${RATE_LIMIT_MAX_REQUESTS:=20}"
export OPERATOR_CONSOLE_TOKEN CHOLONET_HMAC_SECRET RATE_LIMIT_MAX_REQUESTS

run() { sh "$1"; }
run infra/tests/p13_webhook_regression.sh
run infra/tests/p14_webhook_backup_restore.sh
run infra/tests/p15_webhook_continuity_acceptance.sh
printf '%s\n' 'WEBHOOK FULL LIFECYCLE PASS'
