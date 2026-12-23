#!/bin/sh
set -eu
PROJECT=${COMPOSE_PROJECT_NAME:-cholopay-p16}
compose="docker compose -p $PROJECT -f infra/compose.yaml"
cleanup() { $compose down -v --remove-orphans >/dev/null 2>&1 || true; }
trap cleanup EXIT
$compose up -d --build transit-db transit-migrator transit
ready=0
for _ in $(seq 1 30); do
  if $compose exec -T transit wget -qO- http://127.0.0.1:8082/health/ready 2>/dev/null | grep -q '"durable":true'; then ready=1; break; fi
  sleep 1
done
test "$ready" -eq 1
$compose exec -T transit wget -qO- http://127.0.0.1:8082/metrics | grep -q '"service":"transit-synthetic"'
$compose exec -T -e TRANSIT_EVENT_SECRET="${INTERNAL_EVENT_SECRET:-local-test-only}" transit python - <<'PY'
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
import hashlib,hmac,os
sig=hmac.new(os.environ.get('TRANSIT_EVENT_SECRET','local-test-only').encode(),json.dumps(raw,separators=(',',':')).encode(),hashlib.sha256).hexdigest()
status,applied=req('POST','/v1/internal/events',raw,{'X-Transit-Signature':sig})
assert status==200 and applied['status']=='APPLIED'
status,duplicate=req('POST','/v1/internal/events',raw,{'X-Transit-Signature':sig})
assert status==200 and duplicate==applied
with open('/tmp/p16-state.json','w') as state:
    json.dump({'registration':reg,'obligation':ob,'intent':intent,'event':raw,'applied':applied,'signature':sig},state)
PY
$compose restart transit >/dev/null
restarted=0
for _ in $(seq 1 30); do
  if $compose exec -T transit wget -qO- http://127.0.0.1:8082/health/ready 2>/dev/null | grep -q '"durable":true'; then restarted=1; break; fi
  sleep 1
done
test "$restarted" -eq 1
$compose exec -T -e TRANSIT_EVENT_SECRET="${INTERNAL_EVENT_SECRET:-local-test-only}" transit python - <<'PY'
import hashlib,hmac,json,os,urllib.request
with open('/tmp/p16-state.json') as state: saved=json.load(state)
base='http://127.0.0.1:8082'
def get(path):
    with urllib.request.urlopen(base+path) as response:return response.status,json.loads(response.read())
status,obligation=get('/v1/obligations/'+saved['obligation']['id'])
assert status==200 and obligation['status']=='paid'
status,intent=get('/v1/payment-intents/'+saved['intent']['id'])
assert status==200 and intent['id']==saved['intent']['id']
raw=saved['event']; signature=hmac.new(os.environ.get('TRANSIT_EVENT_SECRET','local-test-only').encode(),json.dumps(raw,separators=(',',':')).encode(),hashlib.sha256).hexdigest()
request=urllib.request.Request(base+'/v1/internal/events',data=json.dumps(raw).encode(),method='POST',headers={'Content-Type':'application/json','X-Transit-Signature':signature})
with urllib.request.urlopen(request) as response: replay=json.loads(response.read())
assert replay==saved['applied']
PY
$compose stop transit-db >/dev/null
$compose exec -T transit python - <<'PY'
from urllib.error import HTTPError
from urllib.request import urlopen
try:
    urlopen('http://127.0.0.1:8082/health/ready')
except HTTPError as error:
    assert error.code == 503
else:
    raise AssertionError('readiness unexpectedly remained healthy during database outage')
PY
$compose start transit-db >/dev/null
$compose restart transit >/dev/null
recovered=0
for _ in $(seq 1 30); do
  if $compose exec -T transit wget -qO- http://127.0.0.1:8082/health/ready 2>/dev/null | grep -q '"durable":true'; then recovered=1; break; fi
  sleep 1
done
test "$recovered" -eq 1
printf '%s\n' 'P16 TRANSIT DURABLE PASS' 'P16 TRANSIT RESTART RECOVERY PASS' 'P16 TRANSIT REPLAY IDEMPOTENCY PASS' 'P16 TRANSIT OUTAGE PASS' 'P16 OBSERVABILITY PASS'
