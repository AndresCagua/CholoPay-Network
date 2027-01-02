Fuente de verdad para P17, issue #31.

## Specs

1. **S1 — Durable:** "persistir metadatos de auditoría, exponer consultas paginadas y exportación CSV controlada."
2. **S2 — Authorization:** "verificar autorización fail-closed, reinicio, duplicación y recuperación Docker-only."
3. **S3 — Docker:** "Todo build, migración, base y aceptación se ejecuta dentro de Docker."

## Tasks

- T1 (S1-S3): índice durable, endpoints y pruebas; integrado en PR #32 (`47d736b`), sin SHA individual atribuido a T1.
- T2 (S1-S3): Compose, aceptación y documentación; integrado en PR #32 (`47d736b`), sin SHA individual atribuido a T2.

## Log

- L1. "P17: auditoría durable y exportación sintética del directorio interbancario"
- L2. **Estado fusionado:** PR #32 fusionada el 2026-12-23T22:32:53Z. La implementación está en main. La aceptación Docker pasó con marcadores P17 DIRECTORY AUDIT PASS, P17 PAGINATION PASS, P17 EXPORT PASS, P17 AUTHORIZATION PASS.
- L3. El checkout actual confirma el merge de PR #32 en `47d736b`. L2 conserva los cuatro marcadores de aceptación; este registro no incluye run ID ni salida íntegra del runner y no se repitió la aceptación en la reconciliación documental.
- L4. Corrección del timestamp de L2: el registro actual de GitHub para PR #32 reporta `mergedAt=2026-12-23T23:13:41Z`; el hash de merge confirmado es `47d736b`.
