#!/usr/bin/env bash
# Full synthetic P20 acceptance: new database, then populated V1 transition.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
if [[ $# -ne 0 ]]; then
  printf 'Usage: bash infra/tests/p20_commerce_acceptance.sh\n' >&2
  exit 2
fi
bash "$ROOT/infra/tests/p20_commerce_recovery_acceptance.sh" --full
bash "$ROOT/infra/tests/p20_commerce_recovery_acceptance.sh" --upgrade
printf '%s\n' 'P20 T4 ACCEPTANCE PASS'
