# P13 — Operación integral de webhooks durables

## Alcance

Este runbook opera el ciclo sintético durable de webhooks en PostgreSQL: migraciones V1–V3, endpoints, entregas, outbox, worker, retry, DLQ, recover, replay e idempotencia.

## Arranque y migraciones

```sh
OPERATOR_CONSOLE_TOKEN=local CHOLONET_HMAC_SECRET=local \
docker compose -f infra/compose.yaml up -d webhook-db webhook-migrator gateway webhook-worker
```

`webhook-migrator` ejecuta las migraciones repetibles y registra V1, V2 y V3 en `webhook_schema_migrations`. No borra volúmenes ni datos.

## Aceptación integral

```sh
OPERATOR_CONSOLE_TOKEN=local CHOLONET_HMAC_SECRET=local RATE_LIMIT_MAX_REQUESTS=20 \
docker compose -f infra/compose.yaml --profile acceptance up --build --abort-on-container-exit \
  p9-webhook-durable p11-webhook-concurrency p12-webhook-operations p13-webhook-integral
```

La evidencia esperada es `P9 WEBHOOK DURABLE PASS`, `P11 WEBHOOK CONCURRENCY PASS`, `P12 WEBHOOK OPERATIONS PASS`, `P13 WEBHOOK INTEGRAL PASS` y `P10 TRACEABILITY PASS`.

## Límites

La semántica es at-least-once con deduplicación e idempotencia local. No se afirma exactly-once universal, ordering global, disponibilidad productiva, TLS/mTLS productivo ni dinero real.
