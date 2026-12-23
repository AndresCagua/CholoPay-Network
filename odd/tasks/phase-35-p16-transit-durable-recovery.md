Fuente de verdad para P16, issue #29.

## Specs

1. **S1 — Durable:** "Completar el ciclo durable del dominio de tránsito en una sola entrega grande, reemplazando el estado volátil por PostgreSQL sintético."
2. **S2 — Recovery:** "Persistir estados intermedios y terminales, incluyendo recuperación después de reinicio del servicio."
3. **S3 — Replay:** "Garantizar idempotencia por evento/intención, replay seguro y no duplicación de cargos o constancias."
4. **S4 — Docker:** "Todo build, migración, base, servicio y aceptación debe ejecutarse dentro de Docker."

## Tasks

- T1 (S1-S4): migración, Compose, servicio y pruebas; commit: pendiente.
- T2 (S1-S4): documentación, OpenAPI y aceptación; commit: pendiente.

## Log

L1. "P16: persistencia durable y recuperación completa de tránsito"
