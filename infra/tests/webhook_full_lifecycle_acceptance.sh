#!/bin/sh
set -eu
: "${OPERATOR_CONSOLE_TOKEN:=local}"
: "${CHOLONET_HMAC_SECRET:=local}"
: "${RATE_LIMIT_MAX_REQUESTS:=20}"
export OPERATOR_CONSOLE_TOKEN CHOLONET_HMAC_SECRET RATE_LIMIT_MAX_REQUESTS

run_suite() {
  suite=$1
  [ -f "$suite" ]
  sh "$suite"
}
# Each suite is a separate fail-closed process; no later PASS can mask an earlier failure.
run_suite infra/tests/p13_webhook_regression.sh
run_suite infra/tests/p14_webhook_backup_restore.sh
run_suite infra/tests/p15_webhook_continuity_acceptance.sh
printf '%s\n' 'WEBHOOK FULL LIFECYCLE PASS'
