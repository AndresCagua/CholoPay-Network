# Phase 34 — P15: continuidad operativa completa de webhooks
Issue #27; una entrega integral de continuidad, recuperación y observabilidad.

## Specs

1. "P15: continuidad operativa completa de webhooks"
2. "Extender backup/restore con manifiesto de generación, checksum, metadatos de esquema V1–V3, validación previa y retención sintética."
3. "Agregar un comando/servicio de verificación de backup que restaure en una base aislada, compare endpoints, deliveries, attempts, audit, idempotency, replay, outbox, leases y DLQ, y destruya el destino temporal al finalizar."
4. "Implementar recuperación operativa de trabajos `processing` vencidos con fencing, incluyendo reporte de trabajos recuperados, rechazados y pendientes."
5. "Agregar métricas y health/readiness del worker y del ciclo de backup/restore sin publicar puertos por defecto."
6. "La aceptación debe emitir `P15 WEBHOOK CONTINUITY PASS`; `P15 BACKUP VERIFY PASS`; `P15 WORKER RECOVERY PASS`; `P15 OBSERVABILITY PASS`; `P14 WEBHOOK BACKUP RESTORE PASS`."
7. "Una única PR grande con `Closes #27`."

## Tasks

- T1 (S2-S3): Implementar manifiesto, verificación aislada y recuperación con fencing.
- T2 (S4-S5): Agregar servicios Compose, observabilidad y aceptación Docker.
- T3 (S6): Actualizar contratos, ADRs, runbooks, trazabilidad e inventario.
- T4 (S7): Ejecutar P15 y regresiones P9-P14; abrir única PR.

## Log

- L1. "PUTA MADRE !!!!!!!! HAZA EL PUTO MERGE Y HAZ EL FLUJO DE NUEVO PEDAZO DE BESTIA Y ESTA VEZ UN PR MAS GRANDE !!!!!"
