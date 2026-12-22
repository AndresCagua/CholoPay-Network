# ADR 0018: continuidad operativa de webhooks

- Estado: aceptado para el laboratorio
- Fecha: 2026-12-22

P15 separa tres operaciones Docker: backup, verificación en base aislada y recuperación de leases vencidos. La verificación compara las ocho superficies durables del ciclo (endpoints, deliveries, attempts, audit, idempotency, replay, outbox y DLQ). La recuperación solo libera trabajos `processing` con lease vencido y conserva el modelo at-least-once/fencing.

No se afirma RPO/RTO productivo, PITR/WAL, HA, exactly-once, ordering global ni cifrado productivo.
