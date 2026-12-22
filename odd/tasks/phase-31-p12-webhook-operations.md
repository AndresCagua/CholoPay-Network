# Phase 31 — P12: evidencia operativa de webhooks
Slice grande vinculado a Issue #21.

## Specs

1. "P12 — evidencia operativa de migración, replay y fencing webhook"
2. "Verificar migración repetida sobre un volumen PostgreSQL existente sin borrar datos."
3. "Probar fallo controlado de persistencia anti-replay y recuperación posterior sin poisoning en memoria."
4. "Probar fencing de un lease vencido: el worker antiguo no puede confirmar ni reprogramar un trabajo reclamado por otro worker."
5. "Actualizar OpenAPI, runbook, trazabilidad y aceptación Docker con `P12 WEBHOOK OPERATIONS PASS`."
6. "tras abrirla se dispara una única review manual de CodeRabbit y se espera su resultado."

## Tasks

- T1 (S2-S4): Agregar aceptación Docker observable de esquema, replay y lease fencing.
- T2 (S5): Documentar evidencia, límites y operación en runbook y ODD.
- T3 (S6): Verificar P9/P10/P11/P12, abrir PR y disparar review manual.

## Log

- L1. "Ya estan las revisiones, pilas no te olvides que es una sola revisión por PR, asi que solucionas las revisiónes y haces un merge inmediato para que no se dispare una segunda revisión, luego haces el flujo completo de crear una Issue GRANDE !!!! implementas las soluciones de la issue, creas el PR, disparas el triger de la revisión de codeRabbit y paras."
