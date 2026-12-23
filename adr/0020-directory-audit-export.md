# ADR 0020: auditoría durable del directorio

## Estado
Aceptado para laboratorio sintético.

## Decisión
Los cambios de lifecycle del directorio se consultan mediante una vista interna paginada y una exportación CSV, autorizadas por bearer de operador. El historial PostgreSQL existente es la fuente durable; el índice por participante mantiene consultas acotadas.

## Límites
La exportación contiene datos sintéticos y no afirma HA, exactly-once, ordering global, TLS/mTLS productivo, PITR/WAL ni tracing distribuido.
