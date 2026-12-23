# Plan de pruebas P15

- Crear backup custom y verificar checksum.
- Restaurar en base aislada, validar V1–V3 y comparar fingerprints deterministas de endpoints, deliveries, attempts, audit, idempotency, replay, outbox y DLQ; nunca aceptar la base fuente como destino.
- Preparar un lease real vencido, recuperar con fencing y emitir conteos `recovered`, `rejected` y `pending`; comprobar que un lease excluido queda intacto.
- Conservar si `webhook-worker` estaba activo, iniciarlo solo durante la comprobación y validar health/readiness reales, proceso vivo y métricas de outbox agrupadas por estado.
- Ejecutar `docker compose -f infra/compose.yaml --profile acceptance run --rm webhook-recover` como operación independiente.
- Ejecutar regresiones P9, P10, P11, P12, P13 y P14.
