#!/bin/sh
set -eu
project="cholopay-p21-acceptance-$$"
compose="docker compose -p $project -f disputes/compose.yaml"
curl="docker run --rm --network ${project}_default curlimages/curl:8.10.1"
token=${DISPUTES_API_TOKEN:?set DISPUTES_API_TOKEN}
cleanup(){ $compose down -v --remove-orphans >/dev/null 2>&1 || true; }; trap cleanup EXIT
$compose up -d --build disputes-db disputes-migrator disputes
ready=0
for _ in $(seq 1 40); do
  if $curl -fsS http://disputes:8082/health/ready >/dev/null 2>&1; then ready=1; break; fi
  sleep 1
done
test "$ready" -eq 1
unauthorized=$($curl -sS -o /dev/null -w '%{http_code}' http://disputes:8082/v1/disputes)
test "$unauthorized" = 401
case1=$($curl -fsS -X POST -H "Authorization: Bearer $token" -H 'Content-Type: application/json' -H 'Idempotency-Key: p21-case-a' -d '{"checkout_reference":"co_synthetic_a","reason":"duplicate","description":"synthetic case A"}' http://disputes:8082/v1/disputes)
id1=$(printf '%s' "$case1" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
case2=$($curl -fsS -X POST -H "Authorization: Bearer $token" -H 'Content-Type: application/json' -H 'Idempotency-Key: p21-case-b' -d '{"checkout_reference":"co_synthetic_b","reason":"not_received","description":"synthetic case B"}' http://disputes:8082/v1/disputes)
id2=$(printf '%s' "$case2" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])')
transition=$($curl -fsS -X POST -H "Authorization: Bearer $token" -H 'Content-Type: application/json' -H 'Idempotency-Key: p21-transition-1' -d '{"target":"EVIDENCE_REQUIRED","actor":"operator-demo","reason":"request synthetic receipt","evidence":[{"kind":"receipt","reference":"fixture-1"}]}' "http://disputes:8082/v1/disputes/$id1/transitions")
printf '%s' "$transition" | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["status"]=="EVIDENCE_REQUIRED" and len(d["events"])==2'
page=$($curl -fsS -H "Authorization: Bearer $token" 'http://disputes:8082/v1/disputes?limit=1&offset=0')
printf '%s' "$page" | python3 -c 'import json,sys; p=json.load(sys.stdin); assert len(p["items"])==1 and p["has_more"] and p["next_offset"]==1'
next=$($curl -fsS -H "Authorization: Bearer $token" 'http://disputes:8082/v1/disputes?limit=1&offset=1')
printf '%s' "$next" | python3 -c 'import json,sys; p=json.load(sys.stdin); assert len(p["items"])==1 and not p["has_more"]'
csv=$($curl -fsS -H "Authorization: Bearer $token" 'http://disputes:8082/v1/disputes/export?limit=1&offset=1')
printf '%s' "$csv" | grep -q "$id2"
$compose stop disputes-db >/dev/null
outage=$($curl -sS -o /dev/null -w '%{http_code}' http://disputes:8082/health/ready || true)
test "$outage" = 503
$compose start disputes-db >/dev/null
db_container=$($compose ps -q disputes-db)
db_ready=0
for _ in $(seq 1 40); do
  state=$(docker inspect --format '{{.State.Health.Status}}' "$db_container")
  if [ "$state" = healthy ]; then db_ready=1; break; fi
  sleep 1
done
test "$db_ready" -eq 1
$compose restart disputes >/dev/null
recovered=0
for _ in $(seq 1 40); do
  if $curl -fsS http://disputes:8082/health/ready >/dev/null 2>&1; then recovered=1; break; fi
  sleep 1
done
test "$recovered" -eq 1
replay=$($curl -fsS -X POST -H "Authorization: Bearer $token" -H 'Content-Type: application/json' -H 'Idempotency-Key: p21-case-a' -d '{"checkout_reference":"co_synthetic_a","reason":"duplicate","description":"synthetic case A"}' http://disputes:8082/v1/disputes)
printf '%s' "$replay" | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d["id"]=="'"$id1"'" and d["status"]=="EVIDENCE_REQUIRED" and len(d["events"])==2'
$curl -fsS -H "Authorization: Bearer $token" "http://disputes:8082/v1/disputes/$id1" | python3 -c 'import json,sys; assert json.load(sys.stdin)["id"]=="'"$id1"'"'
ddl_output=$(docker run --rm --network ${project}_default -e PGPASSWORD="$DISPUTES_DB_APP_PASSWORD" postgres:17-alpine psql -h disputes-db -U disputes_app -d disputes -v ON_ERROR_STOP=1 -v VERBOSITY=verbose -c 'CREATE TABLE forbidden_runtime_ddl(id integer)' 2>&1) && { echo 'runtime DB role unexpectedly has DDL privileges' >&2; exit 1; }
printf '%s' "$ddl_output" | grep -q '42501' || { printf '%s\n' "$ddl_output" >&2; exit 1; }
metrics=$($curl -fsS http://disputes:8082/metrics)
echo "$metrics" | grep -q '"cases":2'
printf '%s\n' 'P21 DISPUTES DURABLE PASS' 'P21 LIFECYCLE PASS' 'P21 PAGINATION PASS' 'P21 AUTHORIZATION PASS' 'P21 EXPORT PASS' 'P21 OUTAGE PASS' 'P21 OBSERVABILITY PASS'
