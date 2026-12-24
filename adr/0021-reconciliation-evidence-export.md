# ADR 0021: evidencia de reconciliación

## Estado
Aceptado para laboratorio sintético.

## Decisión
Las ejecuciones de reconciliación se consultan mediante JSON paginado y CSV interno, usando el historial PostgreSQL como fuente durable y el bearer de operador existente.

## Límites
No implica dinero real, exactly-once, ordering global, HA, PITR/WAL, RPO/RTO, TLS/mTLS productivo ni tracing distribuido.
