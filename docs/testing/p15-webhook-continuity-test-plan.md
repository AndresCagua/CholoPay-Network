# Plan de pruebas P15

- Crear backup custom y verificar checksum.
- Restaurar en base aislada y comparar endpoints, deliveries, attempts, audit, idempotency, replay, outbox y DLQ.
- Recuperar leases vencidos y emitir conteo de filas recuperadas.
- Iniciar worker después de la preparación y comprobar health/readiness y métrica de outbox.
- Ejecutar regresiones P9, P10, P11, P12, P13 y P14.
