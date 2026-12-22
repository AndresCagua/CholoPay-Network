import json
import os
import time
import urllib.request

GATEWAY = os.environ.get('GATEWAY_URL', 'http://gateway:8090')
KEY = os.environ.get('GATEWAY_API_KEY', 'sk_sandbox_merchant_rw')

def request(path, method='GET', body=None, headers=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(GATEWAY + path, data=data, method=method, headers={'X-Api-Key': KEY, 'Content-Type': 'application/json', **(headers or {})})
    with urllib.request.urlopen(req, timeout=5) as response:
        return response.status, json.loads(response.read())

status, endpoint = request('/v1/webhook-endpoints', 'POST', {'url': 'http://synthetic.invalid/webhook'})
assert status == 201
endpoint_id = endpoint['id']
status, first = request(f'/v1/webhook-endpoints/{endpoint_id}/deliveries', 'POST', {'event': {'id': 'evt-durable', 'type': 'test'}, 'outcome': 'fail'})
assert status == 202 and first['status'] in {'pending', 'retry_scheduled', 'dead_lettered', 'delivered'}
# El worker debe observar el outbox y conservar el estado en PostgreSQL.
deadline = time.time() + 30
current = {}
while time.time() < deadline:
    status, current = request(f'/v1/webhook-endpoints/{endpoint_id}/deliveries/evt-durable')
    if status == 200 and current.get('status') == 'dead_lettered':
        break
    time.sleep(1)
assert current.get('attempt', 0) >= 2 and current.get('status') == 'dead_lettered', current
status, dlq = request(f'/v1/webhook-endpoints/{endpoint_id}/deliveries/dlq-summary')
assert status == 200 and dlq['size'] == 1 and dlq['event_ids'] == ['evt-durable']
status, duplicate = request(f'/v1/webhook-endpoints/{endpoint_id}/deliveries', 'POST', {'event': {'id': 'evt-durable', 'type': 'test'}, 'outcome': 'fail'})
assert status == 202 and duplicate['attempt'] == current['attempt']
status, metrics = request(f'/v1/webhook-endpoints/{endpoint_id}/deliveries/metrics')
assert status == 200 and metrics['total'] == 1 and metrics['synthetic'] is True
print('P9 WEBHOOK DURABLE PASS')
