# ADR 0015: ciclo durable integral de webhooks

- Estado: aceptado para el laboratorio sintético
- Fecha: 2026-12-22

## Contexto

P9 introdujo PostgreSQL, outbox y worker; P10–P12 agregaron hardening, concurrencia y evidencia operativa. El ciclo debía conservar una única fuente durable sin afirmar garantías productivas.

## Decisión

Mantener PostgreSQL como fuente durable de endpoints, entregas, intentos, auditoría, idempotencia, replay, outbox, leases y DLQ. Compose ejecuta migraciones repetibles V1–V3 y los acceptance runners observan los estados desde HTTP y PostgreSQL dentro de Docker.

## Consecuencias

Se preservan at-least-once, deduplicación e idempotencia. Los locks y `lease_token` reducen carreras locales, pero no crean exactly-once universal ni ordering global. Los datos, URLs y resultados siguen siendo sintéticos.
