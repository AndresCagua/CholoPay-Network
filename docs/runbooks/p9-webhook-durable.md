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

## P11: concurrencia observable

`infra/tests/p11_webhook_concurrency_acceptance.py` dispara ocho solicitudes simultáneas para el mismo `(endpoint_id,event_id)` y verifica que todas reciban la respuesta durable idempotente, que exista una sola entrega y que las métricas no se dupliquen. La prueba se ejecuta como `p11-webhook-concurrency` dentro del perfil `acceptance`.

La prueba demuestra serialización local en PostgreSQL para este caso sintético; no afirma exactly-once universal, ordering global, disponibilidad productiva ni cuotas distribuidas fuera de este almacén.

## P12: operaciones observables

`infra/tests/p12_webhook_operations_acceptance.py` se ejecuta dentro de Docker contra el volumen existente, confirma que las migraciones repetidas dejaron la tabla de replay y `lease_token`, y verifica que una entrega duplicada devuelve el mismo cuerpo idempotente. El worker conserva el fencing por lease en PostgreSQL; esta prueba no afirma exactly-once ni disponibilidad productiva.

## P13: cierre integral

P13 agrega `webhook_schema_migrations` y el servicio `p13-webhook-integral`. La aceptación comprueba el registro versionado V1/V2/V3, una entrega durable, el duplicado idempotente y métricas únicas, y se ejecuta junto con las regresiones P9/P11/P12 y la trazabilidad P10. La evidencia sigue siendo educativa: no prueba ordering global, exactly-once ni disponibilidad productiva.
