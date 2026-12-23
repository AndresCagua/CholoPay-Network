# ADR 0019: persistencia durable de tránsito

## Estado
Aceptado para laboratorio sintético.

## Decisión
El dominio transit usa PostgreSQL aislado como fuente durable desde P16. Las mutaciones de registro, multa, obligación, intención, evento y constancia se conservan en tablas JSONB con claves e índices explícitos. La API mantiene sus contratos y el servicio continúa siendo privado dentro de Compose.

## Consecuencias
El reinicio del proceso no pierde el agregado; la idempotencia por clave y evento impide duplicar resultados. Esto no afirma exactly-once, ordering global, HA productiva, PITR/WAL, RPO/RTO ni dinero real.
