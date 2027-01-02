#!/usr/bin/env bash
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/../.." && pwd)
cd "$ROOT"
command -v docker >/dev/null
mode=${1:-}
if [[ $# -gt 1 || ( -n $mode && $mode != --upgrade && $mode != --full ) ]]; then
  printf 'Usage: %s [--full|--upgrade]\n' "$0" >&2
  exit 2
fi
unset COMMERCE_DB_ADMIN_PASSWORD COMMERCE_DB_MIGRATOR_PASSWORD COMMERCE_DB_APP_PASSWORD COMMERCE_READ_TOKEN
project="p20-recovery-$(date +%s)-$$"
scratch=$(mktemp -d)
compose=()
cleanup() {
  local status=$?
  trap - EXIT
  if (( ${#compose[@]} )); then
    if [[ $status -ne 0 ]]; then
      "${compose[@]}" logs --no-color commerce-migrator commerce >&2 || true
    fi
    "${compose[@]}" down --volumes --remove-orphans >/dev/null || status=1
  fi
  rm -rf -- "$scratch"
  exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# Choose a free /24 from a bounded private pool without a host Python runtime.
networks=$(docker network ls -q)
while IFS= read -r network; do
  [[ -z $network ]] || docker network inspect --format '{{range .IPAM.Config}}{{println .Subnet}}{{end}}' "$network"
done <<<"$networks" >"$scratch/subnets"
subnet=$(docker run --rm -i --network none python:3.12-alpine python -c '
import ipaddress as ip, sys
used = [ip.ip_network(line.strip()) for line in sys.stdin if line.strip() and ":" not in line]
for third in range(256):
    candidate = ip.ip_network(f"10.253.{third}.0/24")
    if not any(candidate.overlaps(network) for network in used):
        print(candidate)
        break
else:
    raise SystemExit("no available subnet in the acceptance pool")
' <"$scratch/subnets")
cat >"$scratch/network.yaml" <<EOF
services:
  commerce-db: {networks: [default]}
  commerce-migrator: {networks: [default]}
  commerce: {networks: [default]}
networks:
  default:
    driver: bridge
    ipam:
      config: [{subnet: "$subnet"}]
EOF
admin_pw="admin-$project"
migrator_pw="migrator-$project"
app_pw="runtime-$project"
read_token="token-$project"
cat >"$scratch/test.env" <<EOF
COMMERCE_DB_ADMIN_PASSWORD=$admin_pw
COMMERCE_DB_MIGRATOR_PASSWORD=$migrator_pw
COMMERCE_DB_APP_PASSWORD=$app_pw
COMMERCE_READ_TOKEN=$read_token
EOF
compose=(docker compose --env-file "$scratch/test.env" -p "$project" -f commerce/compose.yaml -f "$scratch/network.yaml")
"${compose[@]}" config --quiet
psql_as() {
  local user=$1 password=$2; shift 2
  docker run --rm -i --network "${project}_default" -e PGPASSWORD="$password" postgres:17-alpine \
    psql -h commerce-db -U "$user" -d commerce -X -v ON_ERROR_STOP=1 "$@"
}

check_inventory() {
  local expected=$1 actual
  actual=$(docker run --rm --network "${project}_default" curlimages/curl:8.10.1 -fsS http://commerce:8081/v1/inventory)
  docker run --rm --network none python:3.12-alpine python -c '
import json, sys
expected = json.loads(sys.argv[1])["inventory"]
actual = json.loads(sys.argv[2])["items"]
if actual != expected:
    sys.exit("Commerce HTTP inventory differs from the persisted inventory")
' "$expected" "$actual"
}

if [[ $mode == --upgrade ]]; then
  "${compose[@]}" up -d --wait --wait-timeout 90 commerce-db
  # Reproduce the legacy V1 deployment: a table owned by admin with existing state.
  psql_as commerce_admin "$admin_pw" -qc "CREATE ROLE commerce_app LOGIN PASSWORD 'synthetic-legacy-app'"
  psql_as commerce_admin "$admin_pw" -q <commerce/migrations/V1__commerce_checkout_durable.sql
  psql_as commerce_app synthetic-legacy-app -qc     "INSERT INTO commerce_state (id, state) VALUES (1, '{\"inventory\":{\"demo-coffee\":9,\"demo-mug\":5}}')"
  legacy_state=$(psql_as commerce_admin "$admin_pw" -Atqc 'SELECT state::text FROM commerce_state WHERE id=1')
fi

"${compose[@]}" up -d --build commerce-db commerce-migrator commerce
ready=0
for _ in $(seq 1 60); do
  if docker run --rm --network "${project}_default" curlimages/curl:8.10.1 -fsS http://commerce:8081/health/ready >/dev/null 2>&1; then ready=1; break; fi
  sleep 1
done
test "$ready" = 1
if [[ $mode == --full ]]; then
  docker run --rm --network "${project}_default" -e COMMERCE_READ_TOKEN="$read_token"     -v "$ROOT/infra/tests:/tests:ro" -w /tests python:3.12-alpine     python p20_commerce_read_acceptance.py
fi
if [[ $mode == --upgrade ]]; then
  test "$legacy_state" = "$(psql_as commerce_app "$app_pw" -Atqc 'SELECT state::text FROM commerce_state WHERE id=1')"
  test "$(psql_as commerce_admin "$admin_pw" -Atqc "SELECT tableowner FROM pg_tables WHERE schemaname='public' AND tablename='commerce_state'")" = commerce_migrator
  check_inventory "$legacy_state"
  printf '%s\n' 'P20 LEGACY V1 TRANSITION PASS'
fi

# Authenticated minimum grants: runtime can access/mutate the table, migrator
# can create a harmless scoped test relation, and admin can read effective roles.
psql_as commerce_admin "$admin_pw" -Atqc \
  "SELECT rolname || ':' || rolsuper || ':' || rolcreatedb || ':' || rolcreaterole FROM pg_roles WHERE rolname IN ('commerce_admin','commerce_migrator','commerce_app') ORDER BY rolname" \
  >"$scratch/roles.txt"
cat "$scratch/roles.txt"
grep -Eq '^commerce_admin:true:true:true$' "$scratch/roles.txt"
grep -Eq '^commerce_migrator:false:false:false$' "$scratch/roles.txt"
grep -Eq '^commerce_app:false:false:false$' "$scratch/roles.txt"
psql_as commerce_migrator "$migrator_pw" -Atqc 'CREATE TABLE acceptance_migrator_probe (id integer); DROP TABLE acceptance_migrator_probe' >/dev/null
set +e
migrator_wrong_password=$(psql_as commerce_migrator "$app_pw" -v VERBOSITY=verbose -Atqc 'SELECT 1' 2>&1)
migrator_wrong_password_rc=$?
set -e
test "$migrator_wrong_password_rc" -ne 0
printf '%s' "$migrator_wrong_password" | grep -q 'password authentication failed'
printf '%s\n' 'P20 MIGRATOR DDL PASS (distinct runtime credential rejected)'
psql_as commerce_app "$app_pw" -Atqc 'SELECT state FROM commerce_state WHERE id=1' >/dev/null
set +e
runtime_ddl=$(psql_as commerce_app "$app_pw" -v VERBOSITY=verbose -Atqc 'CREATE TABLE acceptance_runtime_forbidden (id integer)' 2>&1)
runtime_rc=$?
set -e
printf 'RUNTIME_DDL exit=%s output=%s\n' "$runtime_rc" "$runtime_ddl"
printf '%s' "$runtime_ddl" | grep -q '42501'
test "$runtime_rc" -ne 0
printf '%s\n' 'P20 ROLE SEPARATION PASS (runtime DDL rejected with SQLSTATE 42501)'

probe=$(docker run --rm --network "${project}_default" -e P20_BASE_URL=http://commerce:8081 -v "$ROOT/infra/tests/p20_commerce_recovery_probe.py:/probe.py:ro" python:3.12-alpine python /probe.py)
cart_id=$(printf '%s\n' "$probe" | awk '/^STATE_IDS /{print $2}')
order_id=$(printf '%s\n' "$probe" | awk '/^STATE_IDS /{print $3}')
checkout_hash=$(printf '%s\n' "$probe" | awk '/^CHECKOUT_HASH /{print $2}')
test -n "$cart_id" && test -n "$order_id" && test -n "$checkout_hash"

# Transaction rollback: a temporary fixture forces the normal API's snapshot
# UPDATE to raise. Assert API rejection and exact durable/public state stability.
before_db=$(psql_as commerce_admin "$admin_pw" -Atqc 'SELECT state::text FROM commerce_state WHERE id=1')
before_api=$(docker run --rm --network "${project}_default" curlimages/curl:8.10.1 -fsS "http://commerce:8081/v1/carts/$cart_id")
psql_as commerce_admin "$admin_pw" -v ON_ERROR_STOP=1 <<'SQL'
CREATE FUNCTION public.p20_acceptance_fail_update() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'p20 acceptance controlled update failure' USING ERRCODE = 'P0001'; END $$;
CREATE TRIGGER p20_acceptance_fail_update BEFORE UPDATE ON public.commerce_state FOR EACH ROW EXECUTE FUNCTION public.p20_acceptance_fail_update();
SQL
trigger_count=$(psql_as commerce_admin "$admin_pw" -Atqc "SELECT count(*) FROM pg_trigger WHERE tgname='p20_acceptance_fail_update' AND NOT tgisinternal")
printf 'ROLLBACK_TRIGGER_COUNT=%s\n' "$trigger_count"
test "$trigger_count" = 1
printf '%s\n' 'ROLLBACK_FIXTURE_INSTALLED'
set +e
mutation_code=$(docker run --rm --network "${project}_default" curlimages/curl:8.10.1 -sS -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' -d '{"sku":"demo-mug","quantity":1}' "http://commerce:8081/v1/carts/$cart_id/items")
set -e
printf 'ROLLBACK_MUTATION_HTTP=%s\n' "$mutation_code"
test "$mutation_code" = 503
failed_db=$(psql_as commerce_admin "$admin_pw" -Atqc 'SELECT state::text FROM commerce_state WHERE id=1')
failed_api=$(docker run --rm --network "${project}_default" curlimages/curl:8.10.1 -fsS "http://commerce:8081/v1/carts/$cart_id")
test "$failed_db" = "$before_db"
test "$failed_api" = "$before_api"
psql_as commerce_admin "$admin_pw" -v ON_ERROR_STOP=1 -c 'DROP TRIGGER p20_acceptance_fail_update ON public.commerce_state; DROP FUNCTION public.p20_acceptance_fail_update()' >/dev/null
printf '%s\n' 'P20 TRANSACTION ROLLBACK PASS'

# Database outage rejects mutation; recovery/restart restores only durable state.
"${compose[@]}" stop commerce-db >/dev/null
outage_code=$(docker run --rm --network "${project}_default" curlimages/curl:8.10.1 -sS -o /dev/null -w '%{http_code}' -X POST -H 'Content-Type: application/json' -d '{"sku":"demo-mug","quantity":1}' "http://commerce:8081/v1/carts/$cart_id/items" || true)
test "$outage_code" = 503
test "$(docker run --rm --network "${project}_default" curlimages/curl:8.10.1 -fsS "http://commerce:8081/v1/carts/$cart_id")" = "$before_api"
printf '%s\n' 'P20 DATABASE OUTAGE PASS'

# A fresh Commerce process must fail closed while the durable DB is unavailable.
"${compose[@]}" stop commerce >/dev/null
"${compose[@]}" up -d --no-deps commerce >/dev/null
commerce_id=$("${compose[@]}" ps -aq commerce)
for _ in $(seq 1 30); do
  [[ $(docker inspect --format '{{.State.Status}}' "$commerce_id") != exited ]] || break
  sleep 1
done
test "$(docker inspect --format '{{.State.Status}} {{.State.ExitCode}}' "$commerce_id")" = 'exited 1'
startup_log=$(docker logs "$commerce_id" 2>&1)
grep -Fq 'commerce database is unavailable during state restoration' <<<"$startup_log"
printf '%s\n' 'P20 STARTUP STATE LOAD FAILURE PASS'
"${compose[@]}" up -d --wait --wait-timeout 90 commerce-db >/dev/null
"${compose[@]}" start commerce >/dev/null
ready=0
for _ in $(seq 1 60); do
  if docker run --rm --network "${project}_default" curlimages/curl:8.10.1 -fsS http://commerce:8081/health/ready >/dev/null 2>&1; then ready=1; break; fi
  sleep 1
done
test "$ready" = 1
after_db=$(psql_as commerce_admin "$admin_pw" -Atqc 'SELECT state::text FROM commerce_state WHERE id=1')
after_api=$(docker run --rm --network "${project}_default" curlimages/curl:8.10.1 -fsS "http://commerce:8081/v1/carts/$cart_id")
test "$after_db" = "$before_db"
check_inventory "$after_db"
test "$after_api" = "$before_api"
order_status=$(docker run --rm --network "${project}_default" curlimages/curl:8.10.1 -sS -o /dev/null -w '%{http_code}' "http://commerce:8081/v1/orders/$order_id")
test "$order_status" = 200
printf '%s\n' 'P20 RESTORE/OUTAGE PASS'
# After startup recovery, replay checkout and compare the result and DB state.
replayed_checkout=$(docker run --rm --network "${project}_default" curlimages/curl:8.10.1 -fsS   -H 'Content-Type: application/json' -H 'Idempotency-Key: p20-recovery-checkout'   -d "{\"cart_id\":\"$cart_id\"}" http://commerce:8081/v1/checkout)
replayed_hash=$(printf '%s' "$replayed_checkout" | docker run --rm -i --network none python:3.12-alpine   python -c 'import hashlib,json,sys; print(hashlib.sha256(json.dumps(json.load(sys.stdin), sort_keys=True).encode()).hexdigest())')
test "$replayed_hash" = "$checkout_hash"
test "$(psql_as commerce_admin "$admin_pw" -Atqc 'SELECT state::text FROM commerce_state WHERE id=1')" = "$after_db"
metrics=$(docker run --rm --network "${project}_default" curlimages/curl:8.10.1 -fsS http://commerce:8081/metrics)
grep -Fq 'commerce-sandbox' <<<"$metrics"
printf '%s\n' 'P20 CHECKOUT DURABLE PASS' 'P20 OUTAGE PASS' 'P20 OBSERVABILITY PASS'
if [[ $mode == --full ]]; then
  printf '%s\n' 'P20 PAGINATION PASS' 'P20 AUTHORIZATION PASS' 'P20 EXPORT PASS'
fi
