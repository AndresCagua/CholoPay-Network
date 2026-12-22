# Phase 28 — P9: entrega webhook durable con PostgreSQL y outbox

Slice funcional grande para llevar el ciclo sintético de entregas webhook desde memoria local hacia persistencia durable y procesamiento desacoplado, manteniendo el entorno educativo Docker-only.

## Specs

1. "UNA ISSUE GRANDE PARA AVANZAR".
2. El siguiente slice debe agrupar una funcionalidad completa, no separar artificialmente contrato, persistencia y operación en PRs pequeñas.
3. Las issues, PR y commits de este slice deben estar en español.
4. El ciclo webhook debe persistir estados, auditoría, idempotencia y DLQ en PostgreSQL; publicar trabajo mediante outbox transaccional y procesarlo con un worker Docker.
5. Deben documentarse explícitamente las garantías reales: at-least-once, deduplicación e idempotencia; no afirmar exactly-once ni ordering global.

## Tasks

- T1 (S1-S5): Diseñar migraciones PostgreSQL, repositorios y modelo durable de entregas, auditoría, idempotencia y DLQ; commit pendiente.
- T2 (S1-S5): Implementar outbox transaccional y worker Docker con reintentos, backoff, timeout y estados observables; commit pendiente.
- T3 (S1-S5): Integrar gateway, APIs, OpenAPI, métricas y recuperación con la fuente PostgreSQL; commit pendiente.
- T4 (S1-S5): Agregar pruebas de integración, fallos, reinicio, duplicación y aceptación Docker completa; commit pendiente.

## Log

- L1. "Ya estas haciendo la nueva issue verdad, tal como te dije"
- L2. La nueva issue agrupa persistencia, outbox, worker, integración, contratos y aceptación en un único slice grande para evitar PRs fragmentadas.
