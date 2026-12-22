import json
import os
import time
import urllib.request

import psycopg

GATEWAY = os.environ.get('GATEWAY_URL', 'http://gateway:8090')
KEY = os.environ.get('GATEWAY_API_KEY', 'sk_sandbox_merchant_rw')
DATABASE_URL = os.environ['DATABASE_URL']


def request(path, method='GET', body=None, idempotency_key=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(
        GATEWAY + path,
        data=data,
        method=method,
        headers={'X-Api-Key': KEY, 'Content-Type': 'application/json', **({'Idempotency-Key': idempotency_key} if idempotency_key else {})},
    )
    with urllib.request.urlopen(req, timeout=5) as response:
        return response.status, json.loads(response.read())


status, endpoint = request('/v1/webhook-endpoints', 'POST', {'url': 'http://synthetic.invalid/p12'})
assert status == 201
endpoint_id = endpoint['id']
status, first = request(
    f'/v1/webhook-endpoints/{endpoint_id}/deliveries',
    'POST',
    {'event': {'id': 'evt-p12-operations', 'type': 'operations'}, 'outcome': 'fail'},
)
assert status == 202 and first['attempt'] == 0
status, duplicate = request(
    f'/v1/webhook-endpoints/{endpoint_id}/deliveries',
    'POST',
    {'event': {'id': 'evt-p12-operations', 'type': 'operations'}, 'outcome': 'fail'},
)
assert status == 202 and duplicate == first

deadline = time.time() + 30
current = {}
while time.time() < deadline:
    status, current = request(f'/v1/webhook-endpoints/{endpoint_id}/deliveries/evt-p12-operations')
    if status == 200 and current.get('status') == 'dead_lettered':
        break
    time.sleep(1)
assert current.get('status') == 'dead_lettered' and current.get('attempt', 0) >= 2, current
status, recovered = request(f'/v1/webhook-endpoints/{endpoint_id}/deliveries/evt-p12-operations/recover', 'POST', {}, 'p12-recover-1')
assert status == 202 and recovered['status'] == 'recovered'
status, recovered_again = request(f'/v1/webhook-endpoints/{endpoint_id}/deliveries/evt-p12-operations/recover', 'POST', {}, 'p12-recover-1')
assert status == 202 and recovered_again == recovered

# Re-run both migrations against already-created synthetic data and verify preservation.
with psycopg.connect(DATABASE_URL) as connection:
    with connection.cursor() as cursor:
        for path in ('/migrations/V1__webhooks_durables.sql', '/migrations/V2__webhooks_durable_hardening.sql'):
            cursor.execute(open(path, encoding='utf-8').read())
        cursor.execute('SELECT count(*) FROM webhook_endpoints WHERE id=%s', (endpoint_id,))
        assert cursor.fetchone() == (1,)
        cursor.execute('SELECT count(*) FROM webhook_deliveries WHERE endpoint_id=%s AND event_id=%s', (endpoint_id, 'evt-p12-operations'))
        assert cursor.fetchone() == (1,)
        cursor.execute("SELECT to_regclass('public.webhook_replayed_signatures'), to_regclass('public.webhook_outbox')")
        assert cursor.fetchone() == ('webhook_replayed_signatures', 'webhook_outbox')
        cursor.execute("SELECT 1 FROM information_schema.columns WHERE table_name='webhook_outbox' AND column_name='lease_token'")
        assert cursor.fetchone() == (1,)

print('P12 WEBHOOK OPERATIONS PASS')
