# Durable webhook store contract

The durable store owns endpoint identity, replay keys, delivery uniqueness, audit history, idempotency responses, outbox state, and DLQ state.

`createDelivery` serializes admissions per endpoint and returns the durable existing result for a duplicate `(endpoint_id,event_id)`. `rememberReplay` persists before updating the in-memory cache. Errors remain controlled at the HTTP boundary.
