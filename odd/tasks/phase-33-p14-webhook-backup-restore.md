# Phase 33 — P14: backup, restore y recuperación durable de webhooks
Issue #25; slice integral con operación, scripts, aceptación, documentación y regresiones.

## Specs

1. "P14: backup, restore y recuperación durable de webhooks"
2. "Crear scripts Docker-only de backup y restore para `webhook-db` con validación de checksum, esquema V1–V3 y datos sintéticos."
3. "Probar restauración sobre un volumen limpio y rechazo de un backup corrupto sin mutar el destino."
4. "La aceptación debe emitir `P14 WEBHOOK BACKUP RESTORE PASS`."
5. "Una única PR grande con `Closes #25`, etiqueta `type:feature`, una review manual de CodeRabbit y espera posterior al trigger."

## Tasks

- T1 (S2): Crear scripts de backup/restore PostgreSQL con checksum y validación.
- T2 (S3): Agregar acceptance Docker de backup, restore limpio, corrupción y regresiones.
- T3 (S4): Documentar operación, recuperación y límites en ADR/runbooks/trazabilidad.
- T4 (S5): Verificar Docker, abrir PR grande y disparar review manual.

## Log

- L1. "Animal algo hiciste mal ese job está colgado y ni siquiera has hecho el merge de la PR que es la primera parte del flujo"
- L2. **Estado fusionado:** PR #26 fusionada el 2026-12-22T20:44:16Z. La implementación está en main. La aceptación Docker pasó con marcadores P14 WEBHOOK BACKUP RESTORE PASS.
- L3. El checkout actual confirma el merge de PR #26 en `e2293d1`. L2 conserva el marcador de aceptación; este registro no incluye run ID ni salida íntegra del runner y no se repitió la aceptación en la reconciliación documental.
- L4. Corrección del timestamp de L2: el registro actual de GitHub para PR #26 reporta `mergedAt=2026-12-22T21:28:24Z`; el hash de merge confirmado es `e2293d1`.
