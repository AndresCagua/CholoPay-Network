import json
import os
import urllib.request

import psycopg

GATEWAY = os.environ.get('GATEWAY_URL', 'http://gateway:8090')
KEY = os.environ.get('GATEWAY_API_KEY', 'sk_sandbox_merchant_rw')
DATABASE_URL = os.environ['DATABASE_URL']


def request(path, method='GET', body=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(
        GATEWAY + path,
        data=data,
        method=method,
        headers={'X-Api-Key': KEY, 'Content-Type': 'application/json'},
    )
    with urllib.request.urlopen(req, timeout=5) as response:
        return response.status, json.loads(response.read())


# The migrator is deliberately rerun by Compose against the existing volume.
with psycopg.connect(DATABASE_URL) as connection:
    with connection.cursor() as cursor:
        cursor.execute("SELECT to_regclass('public.webhook_replayed_signatures'), to_regclass('public.webhook_outbox')")
        replay_table, outbox_table = cursor.fetchone()
        assert replay_table == 'webhook_replayed_signatures'
        assert outbox_table == 'webhook_outbox'
        cursor.execute("SELECT 1 FROM information_schema.columns WHERE table_name='webhook_outbox' AND column_name='lease_token'")
        assert cursor.fetchone() == (1,)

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

print('P12 WEBHOOK OPERATIONS PASS')
