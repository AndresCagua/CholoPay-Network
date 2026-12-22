# Gateway durable store test plan

- Duplicate `(endpoint_id,event_id)` admissions serialize through the endpoint advisory lock.
- Existing durable delivery responses are returned without a unique-constraint error.
- Replay persistence precedes in-memory cache mutation.
- Capacity rejection is per endpoint and transactionally serialized.

The executable integration proof lives in `infra/tests/` because it requires PostgreSQL and is Docker-only.
