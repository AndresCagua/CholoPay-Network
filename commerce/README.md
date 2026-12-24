# Commerce sandbox P20

Servicio sintético de checkout, sin dinero real, persistido en PostgreSQL para demostrar recuperación. Todo se ejecuta con Docker:

```sh
docker compose -f compose.yaml up --build commerce
docker compose -f compose.yaml --profile test run --rm commerce-test
docker compose -f compose.yaml down -v
```

La API no publica puertos por defecto. `COMMERCE_READ_TOKEN` protege lecturas de órdenes. `GET /v1/orders?limit=1&offset=0` devuelve `items`, `has_more` y `next_offset`; `GET /v1/orders/export` devuelve CSV paginado por la evidencia disponible. Las respuestas de error usan `{error,message}`. `GET /health/ready` devuelve 503 si PostgreSQL no está disponible. La persistencia usa un snapshot JSONB transaccional; no afirma exactly-once, ordering global, HA, PITR/WAL, RPO/RTO, TLS/mTLS ni dinero real.

Endpoints heredados: `/health/live`, `/v1/catalog`, carritos, órdenes, checkout y confirmación sintéticos. El adaptador de gateway continúa siendo sintético por defecto.
