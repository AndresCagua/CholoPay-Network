# Webhooks durables P9

La pasarela y `webhook-worker` usan `webhook-db` (PostgreSQL) para endpoints, entregas, intentos, auditoría, idempotencia, outbox y DLQ. Las migraciones `db/migrations/V1__webhooks_durables.sql` y `db/migrations/V2__webhooks_durable_hardening.sql` se ejecutan repetidamente dentro de Compose mediante `webhook-migrator`, sin borrar volúmenes ni datos existentes.

## Garantías

- La publicación y la primera entrega se escriben en una transacción común.
- La semántica es at-least-once con deduplicación por `(endpoint_id,event_id)` e idempotencia durable por operación.
- No se promete exactly-once, ordering global ni disponibilidad productiva.
- Las URLs y outcomes son sintéticos; el worker no envía dinero ni convierte este laboratorio en un cliente HTTP real.
- La autenticación de lectura/escritura permanece fail-closed y los errores conservan `{error,message}`.
- El anti-replay se confirma en PostgreSQL antes de actualizar el cache en memoria; un fallo de persistencia no envenena el proceso.
- La capacidad educativa de 1.000 entregas por endpoint usa un lock transaccional por endpoint; no es una cuota global ni una garantía productiva.
- Cada trabajo del worker tiene un `lease_token`; un worker que perdió su lease no puede confirmar ni reprogramar ese trabajo.

## Docker

```sh
OPERATOR_CONSOLE_TOKEN=local CHOLONET_HMAC_SECRET=local docker compose -f infra/compose.yaml build gateway webhook-worker
OPERATOR_CONSOLE_TOKEN=local CHOLONET_HMAC_SECRET=local docker compose -f infra/compose.yaml up --build gateway webhook-worker
```

No se publican puertos nuevos por defecto; gateway y worker se comunican en la red interna de Compose.
