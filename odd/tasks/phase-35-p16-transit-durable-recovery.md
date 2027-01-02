Fuente de verdad para P16, issue #29.

## Specs

1. **S1 — Durable:** "Completar el ciclo durable del dominio de tránsito en una sola entrega grande, reemplazando el estado volátil por PostgreSQL sintético."
2. **S2 — Recovery:** "Persistir estados intermedios y terminales, incluyendo recuperación después de reinicio del servicio."
3. **S3 — Replay:** "Garantizar idempotencia por evento/intención, replay seguro y no duplicación de cargos o constancias."
4. **S4 — Docker:** "Todo build, migración, base, servicio y aceptación debe ejecutarse dentro de Docker."

## Tasks

- T1 (S1-S4): migración, Compose, servicio y pruebas; integrado en PR #30 (`77923a5`), sin SHA individual atribuido a T1.
- T2 (S1-S4): documentación, OpenAPI y aceptación; integrado en PR #30 (`77923a5`), sin SHA individual atribuido a T2.

## Log

- L1. "P16: persistencia durable y recuperación completa de tránsito"
- L2. **Estado fusionado:** PR #30 fusionada el 2026-12-23T21:58:41Z. La implementación está en main. La aceptación Docker pasó con marcadores P16 TRANSIT DURABLE PASS, P16 TRANSIT RESTART RECOVERY PASS, P16 TRANSIT REPLAY IDEMPOTENCY PASS, P16 TRANSIT OUTAGE PASS, P16 OBSERVABILITY PASS.
- L3. El checkout actual confirma el merge de PR #30 en `77923a5`. L2 conserva los cinco marcadores de aceptación; este registro no incluye run ID ni salida íntegra del runner y no se repitió la aceptación en la reconciliación documental.
- L4. Corrección del timestamp de L2: el registro actual de GitHub para PR #30 reporta `mergedAt=2026-12-23T22:26:33Z`; el hash de merge confirmado es `77923a5`.
