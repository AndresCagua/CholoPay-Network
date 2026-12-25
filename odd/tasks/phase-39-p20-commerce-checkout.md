# P20 — checkout durable y recuperación sintética de commerce
Issue #37 · Rama `feat/p20-commerce-checkout-durable` · Riesgo: item 1, 2 y 5.

## Specs
1. `## Include PostgreSQL aislado y migración versionada para órdenes, intents, estados y eventos.` — adaptado al snapshot JSONB existente de commerce.
2. `## Implementar persistencia transaccional e idempotencia por checkout key.`
3. `## Exponer endpoints internos de consulta paginada, exportación CSV y métricas.`
4. `## Validar bearer de operador/merchant y respuestas {error,message}.`
5. `## Verificar restart, replay, outage y recuperación con datos previos.`
6. `## Actualizar Compose, OpenAPI, ADR, runbook, README, trazabilidad y pruebas.`
7. `## La aceptación debe emitir P20 CHECKOUT DURABLE PASS, P20 PAGINATION PASS, P20 AUTHORIZATION PASS, P20 EXPORT PASS, P20 OUTAGE PASS y P20 OBSERVABILITY PASS.`

## Tasks
- T1 S1-S2, route: inline, commit: 198a2c3 (correction pending).
- T2 S3-S5, route: inline, commit: pending.
- T3 S6-S7, route: inline, commit: pending.

## Log
- L1: Implementa issue #37 P20 de checkout durable sintético de commerce, verifica en Docker, crea PR y dispara revisión manual.
- L2: CodeRabbit PR #38 informó riesgo de pérdida de estado si falla restauración, éxito en memoria ante fallo DB, mutaciones locales sin rollback, offset inválido, README engañoso de paginación, aceptación sin replay/lectura/export funcional, token de lectura público y rol/credenciales DB compartidos. Correcciones deben preservar scope P20.
