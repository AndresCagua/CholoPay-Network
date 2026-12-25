"""Create one Costa outbox event while the Kafka broker is intentionally stopped."""
import base64, hashlib, hmac, json, os, time, urllib.request, uuid

body = {
    "sourceAccountId": "00000000-0000-4000-8000-000000000001",
    "destinationAccountId": "00000000-0000-4000-8000-000000000002",
    "sourceParticipantId": "00000000-0000-4000-8000-000000000101",
    "destinationParticipantId": "00000000-0000-4000-8000-000000000102",
    "sourceNetworkId": "00000000-0000-4000-8000-000000000201",
    "destinationNetworkId": "00000000-0000-4000-8000-000000000202",
    "amountMinor": 125,
    "currency": "USD",
    "correlationId": str(uuid.uuid4()),
    "causationId": str(uuid.uuid4()),
    "traceId": "phase20-kafka",
}
key = "phase20-kafka-" + str(uuid.uuid4())
fields = [body.get(name) for name in ("sourceAccountId", "destinationAccountId", "sourceParticipantId", "destinationParticipantId", "sourceNetworkId", "destinationNetworkId", "amountMinor", "currency")]
fields += [key] + [body.get(name) for name in ("correlationId", "causationId", "traceId", "occurredAt")]
canonical = ":".join("-" if value is None else base64.b64encode(str(value).encode()).decode() for value in fields)
timestamp, request_id = str(int(time.time())), str(uuid.uuid4())
message = f"{timestamp}.{request_id}.{canonical}".encode()
signature = base64.b64encode(hmac.new(os.environ["NETWORK_ADAPTER_SECRET"].encode(), message, hashlib.sha256).digest()).decode()
request = urllib.request.Request(
    "http://bank-core:8080/internal/v1/inter-network/transfers",
    data=json.dumps(body).encode(), method="POST",
    headers={"Content-Type": "application/json", "Idempotency-Key": key,
             "X-CholoPay-Request-Timestamp": timestamp, "X-CholoPay-Request-Id": request_id,
             "X-CholoPay-Signature": signature},
)
with urllib.request.urlopen(request, timeout=10) as response:
    result = json.loads(response.read())
print(json.dumps({"event_id": result["eventId"], "transfer_id": result["transferId"]}, sort_keys=True))
