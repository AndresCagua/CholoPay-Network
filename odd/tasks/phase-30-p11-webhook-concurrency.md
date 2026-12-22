# Phase 30 — P11: carrera de eventos webhook y evidencia concurrente
Slice grande vinculado a Issue #19; implementación, persistencia, worker, aceptación y documentación en una sola PR.

## Specs

1. "pero papito lindo cuando te digo que hagas la issue es para que hagas todo la issue implementes la solucion, hagas la PR y dispares el triguer manual de la revisión de coderabbit alli si paras para esperar la revisión xq esa revisión toma entre 15 a 30 min"
2. "Hacer que dos solicitudes concurrentes con el mismo `endpoint_id` y `event_id` devuelvan la misma respuesta idempotente, sin exponer una violación de unicidad como error interno."
3. "Agregar una aceptación Docker observable para migración repetida, replay fallido, límite concurrente y fencing del worker."
4. "Toda la aceptación debe ejecutarse dentro de Docker e informar `P11 WEBHOOK CONCURRENCY PASS`, además de repetir P9 y P10."
5. "Las issues, PR y commits de este slice deben estar en español."

## Tasks

- T1 (S2): Hacer idempotente la admisión concurrente de entregas en gateway/store sin errores internos.
- T2 (S3): Agregar aceptación Docker de concurrencia, migración repetida, replay fallido y fencing.
- T3 (S4): Actualizar runbook, OpenAPI, README y trazabilidad con evidencia y límites.
- T4 (S5): Verificar Docker, commit `20261222: ...`, abrir PR con `Closes #19` y disparar una única review manual de CodeRabbit.

## Log

- L1. "pero hermanito lindo hiciste la issue y ya de una vez la implementaste y creaste el PR ???"
- L2. El usuario aclaró que crear una issue implica implementar todo el slice, abrir la PR y disparar el trigger manual, deteniéndose únicamente para esperar la review de CodeRabbit.
- L3. Se agregó una aceptación Docker concurrente que verifica ocho admisiones simultáneas, una entrega durable y métricas sin duplicación.
