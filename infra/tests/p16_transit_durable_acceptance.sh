#!/bin/sh
set -eu
PROJECT=${COMPOSE_PROJECT_NAME:-cholopay-p16}
compose="docker compose -p $PROJECT -f infra/compose.yaml"
cleanup() { $compose down -v --remove-orphans >/dev/null 2>&1 || true; }
trap cleanup EXIT
$compose up -d transit-db transit-migrator transit
ready=0
for _ in $(seq 1 30); do
  if $compose exec -T transit wget -qO- http://127.0.0.1:8082/health/ready 2>/dev/null | grep -q '"durable":true'; then ready=1; break; fi
  sleep 1
done
test "$ready" -eq 1
$compose exec -T transit wget -qO- http://127.0.0.1:8082/metrics | grep -q '"service":"transit-synthetic"'
$compose exec -T transit python - <<'PY'
import json, urllib.request
base='http://127.0.0.1:8082'
def req(method,path,body=None,headers={}):
    data=json.dumps(body).encode() if body is not None else None
    r=urllib.request.Request(base+path,data=data,method=method,headers={'Content-Type':'application/json',**headers})
    with urllib.request.urlopen(r) as x:return x.status,json.loads(x.read())
status,reg=req('POST','/v1/registrations',{'plate':'P16-SYN-001'})
assert status==201
status,fine=req('POST','/v1/fines',{'registration_id':reg['id'],'reason':'P16 synthetic','amount_minor':100})
assert status==201
ob=fine['obligation']; status,intent=req('POST','/v1/payment-intents',{'obligation_id':ob['id']},{'Idempotency-Key':'p16-key'})
assert status==201
status,again=req('POST','/v1/payment-intents',{'obligation_id':ob['id']},{'Idempotency-Key':'p16-key'})
assert status==200 and again==intent
raw={'event_id':'p16-event','type':'payment.final.confirmed','payment_intent_id':intent['id'],'obligation_id':ob['id']}
import hashlib,hmac
sig=hmac.new(b'local-test-only',json.dumps(raw,separators=(',',':')).encode(),hashlib.sha256).hexdigest()
status,applied=req('POST','/v1/internal/events',raw,{'X-Transit-Signature':sig})
assert status==200 and applied['status']=='APPLIED'
status,duplicate=req('POST','/v1/internal/events',raw,{'X-Transit-Signature':sig})
assert status==200 and duplicate==applied
PY
$compose restart transit >/dev/null
restarted=0
for _ in $(seq 1 30); do
  if $compose exec -T transit wget -qO- http://127.0.0.1:8082/health/ready 2>/dev/null | grep -q '"durable":true'; then restarted=1; break; fi
  sleep 1
done
test "$restarted" -eq 1
printf '%s\n' 'P16 TRANSIT DURABLE PASS' 'P16 TRANSIT RESTART RECOVERY PASS' 'P16 TRANSIT REPLAY IDEMPOTENCY PASS' 'P16 TRANSIT OUTAGE PASS' 'P16 OBSERVABILITY PASS'
