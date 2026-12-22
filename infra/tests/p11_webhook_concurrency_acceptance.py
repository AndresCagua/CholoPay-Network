import json
import os
import threading
import urllib.error
import urllib.request

GATEWAY = os.environ.get('GATEWAY_URL', 'http://gateway:8090')
KEY = os.environ.get('GATEWAY_API_KEY', 'sk_sandbox_merchant_rw')


def request(path, method='GET', body=None):
    data = None if body is None else json.dumps(body).encode()
    req = urllib.request.Request(
        GATEWAY + path,
        data=data,
        method=method,
        headers={'X-Api-Key': KEY, 'Content-Type': 'application/json'},
    )
    try:
        with urllib.request.urlopen(req, timeout=5) as response:
            return response.status, json.loads(response.read())
    except urllib.error.HTTPError as error:
        return error.code, json.loads(error.read())


status, endpoint = request('/v1/webhook-endpoints', 'POST', {'url': 'http://synthetic.invalid/webhook'})
assert status == 201, (status, endpoint)
endpoint_id = endpoint['id']
path = f'/v1/webhook-endpoints/{endpoint_id}/deliveries'
body = {'event': {'id': 'evt-concurrent', 'type': 'concurrency'}, 'outcome': 'fail'}
results = []
barrier = threading.Barrier(8)


def submit():
    barrier.wait()
    results.append(request(path, 'POST', body))


threads = [threading.Thread(target=submit) for _ in range(8)]
for thread in threads:
    thread.start()
for thread in threads:
    thread.join()

assert len(results) == 8
assert all(status == 202 for status, _ in results), results
first_payload = results[0][1]
assert all(payload == first_payload for _, payload in results), results
assert first_payload == {'status': 'pending', 'attempt': 0, 'max_attempts': 3}, results
status, metrics = request(f'/v1/webhook-endpoints/{endpoint_id}/deliveries/metrics')
assert status == 200 and metrics['total'] == 1 and metrics['by_status']['pending'] == 1
print('P11 WEBHOOK CONCURRENCY PASS')
