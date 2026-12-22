# Phase 32 — P13: cierre integral del ciclo durable de webhooks
Issue #23; un único slice grande que consolida migraciones, concurrencia, worker, aceptación y operación.

## Specs

1. "P13 — cierre integral del ciclo durable de webhooks"
2. "Agrupar en una única entrega grande y revisable el cierre operativo del ciclo durable de webhooks que quedó repartido entre P9, P10, P11 y P12."
3. "Introducir un runner de migraciones durable y versionado que registre qué migraciones se aplicaron."
4. "Probar fencing real del worker con dos consumidores, expiración/reclamación de lease y rechazo de confirmaciones del worker vencido."
5. "Agregar aceptación Docker integral que ejercite migración, replay, concurrencia, worker, reinicio, DLQ, recuperación y observabilidad."
6. "Tras disparar el trigger manual, se detiene el flujo para esperar la review."

## Tasks

- T1 (S3): Crear registro durable de migraciones y runner Compose repetible.
- T2 (S4): Consolidar aceptación integral de webhook y evidencia de worker/operación.
- T3 (S5): Actualizar runbook, OpenAPI, README y trazabilidad.
- T4 (S6): Verificar, abrir una única PR grande y disparar review manual.

## Log

- L1. "y el nuevo flujo de la nueva issue ????? debes hacer unas issue con una implementacion grande las ultimas 3 PR tranquilamente pudieron ser uno solo !!!!!!!!!!1"
