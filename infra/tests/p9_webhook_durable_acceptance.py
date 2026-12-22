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
time.sleep(2)
status, current = request(f'/v1/webhook-endpoints/{endpoint_id}/deliveries/evt-durable')
assert status == 200 and current['attempt'] >= 1
status, duplicate = request(f'/v1/webhook-endpoints/{endpoint_id}/deliveries', 'POST', {'event': {'id': 'evt-durable', 'type': 'test'}, 'outcome': 'fail'})
assert status == 202 and duplicate['attempt'] == current['attempt']
status, metrics = request(f'/v1/webhook-endpoints/{endpoint_id}/deliveries/metrics')
assert status == 200 and metrics['total'] == 1 and metrics['synthetic'] is True
print('P9 WEBHOOK DURABLE PASS')
