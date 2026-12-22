import json
import os
import urllib.request

import psycopg

GATEWAY = os.environ.get('GATEWAY_URL', 'http://gateway:8090')
KEY = os.environ.get('GATEWAY_API_KEY', 'sk_sandbox_merchant_rw')
DATABASE_URL = os.environ['DATABASE_URL']


def request(path, method='GET', body=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(GATEWAY + path, data=data, method=method, headers={'X-Api-Key': KEY, 'Content-Type': 'application/json'})
    with urllib.request.urlopen(req, timeout=5) as response:
        return response.status, json.loads(response.read())


with psycopg.connect(DATABASE_URL) as connection:
    with connection.cursor() as cursor:
        cursor.execute('SELECT version FROM webhook_schema_migrations ORDER BY version')
        versions = [row[0] for row in cursor.fetchall()]
        assert versions == ['V1__webhooks_durables.sql', 'V2__webhooks_durable_hardening.sql', 'V3__webhooks_migration_registry.sql']
        cursor.execute("SELECT 1 FROM information_schema.columns WHERE table_name='webhook_outbox' AND column_name='lease_token'")
        assert cursor.fetchone() == (1,)

status, endpoint = request('/v1/webhook-endpoints', 'POST', {'url': 'http://synthetic.invalid/p13'})
assert status == 201
endpoint_id = endpoint['id']
status, created = request(f'/v1/webhook-endpoints/{endpoint_id}/deliveries', 'POST', {'event': {'id': 'evt-p13-integral', 'type': 'integral'}, 'outcome': 'fail'})
assert status == 202 and created['attempt'] == 0
status, duplicate = request(f'/v1/webhook-endpoints/{endpoint_id}/deliveries', 'POST', {'event': {'id': 'evt-p13-integral', 'type': 'integral'}, 'outcome': 'fail'})
assert status == 202 and duplicate == created
status, metrics = request(f'/v1/webhook-endpoints/{endpoint_id}/deliveries/metrics')
assert status == 200 and metrics['total'] == 1
print('P13 WEBHOOK INTEGRAL PASS')
