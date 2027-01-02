# P20 — checkout durable y recuperación sintética de commerce
Issue #37 · Riesgo: item 1, 2 y 5 según tarea ODD.

## Specs
1. `## Include PostgreSQL aislado y migración versionada para órdenes, intents, estados y eventos.` — adaptado al snapshot JSONB existente de commerce.
2. `## Implementar persistencia transaccional e idempotencia por checkout key.`
3. `## Exponer endpoints internos de consulta paginada, exportación CSV y métricas.`
4. `## Validar bearer de operador/merchant y respuestas {error,message}.`
5. `## Verificar restart, replay, outage y recuperación con datos previos.`
6. `## Actualizar Compose, OpenAPI, ADR, runbook, README, trazabilidad y pruebas.`
7. `## La aceptación debe emitir P20 CHECKOUT DURABLE PASS, P20 PAGINATION PASS, P20 AUTHORIZATION PASS, P20 EXPORT PASS, P20 OUTAGE PASS y P20 OBSERVABILITY PASS.`

## Tasks
- T1 S1-S2, route: inline; cambios incluidos en PR #38 (`845ed78`), pero aceptación posterior a los findings aún no verificada.
- T2 S3-S5, route: inline; cambios incluidos en PR #38 (`845ed78`), pero aceptación posterior a los findings aún no verificada.
- T3 S6-S7, route: inline; documentación/contratos incluidos en PR #38 (`845ed78`), pero aceptación posterior a los findings aún no verificada.
- T4 — Verificación de findings: abierta. Para cada hallazgo de L2, enlazar una prueba/resultado focalizado del checkout actual o registrar que sigue abierto; si el comportamiento ya existe pero no hay evidencia, obtenerla antes de cerrar. No implementar por inferencia ni declarar aceptación por el merge. Los criterios y resultados pendientes se detallan abajo y en `docs/testing/p20-commerce-test-plan.md`.

| Finding de L2 | Estado documentado en el checkout | Aceptación que falta para cerrar el finding |
|---|---|---|
| Pérdida de estado si falla la restauración | No hay resultado focalizado posterior a L2. | Con estado durable sintético conocido, inducir la falla de restauración y demostrar, tras recuperar y reiniciar, que no se pierde ni publica un estado parcial. Registrar consulta, snapshot/filas y resultado del runner. |
| Respuesta exitosa/en memoria cuando falla PostgreSQL | No hay resultado focalizado posterior a L2. | Detener o hacer fallar la DB antes de una mutación; demostrar respuesta no exitosa y ausencia de estado solo en memoria antes y después de recuperar la DB. |
| Mutaciones locales sin rollback | No hay resultado focalizado posterior a L2. | Inyectar error antes del commit de una mutación y demostrar que respuesta, lectura y estado durable no reflejan el cambio rechazado. |
| Offset inválido | No hay resultado focalizado posterior a L2. | Probar límites y valores negativos de `limit`/`offset`; documentar el status y la respuesta contractual y demostrar que no se omiten ni duplican órdenes. |
| README describe incorrectamente la paginación | El README de PR #38 ya distinguía lista JSON por offset de CSV completo y coincide con `api/commerce.openapi.yaml`; los ejemplos actuales también lo explicitan. L2 no conserva el comentario literal ni su ruta/línea, así que no puede atribuirse una corrección concreta a ese finding. No hay contradicción de paginación reproducible en los documentos actuales. | La parte documental se considera coherente en el checkout, sin afirmar qué comentario exacto la originó; no prueba comportamiento runtime. La aceptación de paginación sigue pendiente en la fila de offset. |
| Aceptación sin replay, lectura y exportación funcionales | El plan describe los escenarios, pero no hay salida de aceptación posterior a L2 que los demuestre. | Ejecutar y registrar replay de la misma clave, lectura del estado durable y exportación CSV con IDs/cantidad/headers cotejados con el estado sintético. |
| Token de lectura público | No hay resultado de autorización focalizado posterior a L2. | Probar ausencia, token inválido y token configurado; demostrar denegación de los dos primeros, lectura sin mutación para el último y que ningún token predeterminado se acepta. |
| Rol/credenciales DB compartidos | No hay resultado runtime de privilegios posterior a L2. | Registrar usuarios/grants efectivos; demostrar separación de admin, migrator y runtime, rechazo de DDL para runtime y privilegios mínimos documentados sin exponer secretos. |

## Log
- L1: Implementa issue #37 P20 de checkout durable sintético de commerce, verifica en Docker, crea PR y dispara revisión manual.
- L2: CodeRabbit PR #38 informó riesgo de pérdida de estado si falla restauración, éxito en memoria ante fallo DB, mutaciones locales sin rollback, offset inválido, README engañoso de paginación, aceptación sin replay/lectura/export funcional, token de lectura público y rol/credenciales DB compartidos. Correcciones deben preservar scope P20.
- L3. **Estado fusionado:** PR #38 fusionada el 2026-12-24T01:55:33Z. La implementación está en main. Los hallazgos de revisión pendientes según L2 requieren verificación adicional antes de considerar P20 completamente aceptada.
- L4. El checkout actual confirma el merge de PR #38 en `845ed78`; no se ejecutó ni se encontró en esta reconciliación evidencia posterior que cierre cada finding de L2. T4 permanece abierta como verificación, no como solicitud de implementación.
- L5. Corrección del timestamp de L3: el registro actual de GitHub para PR #38 reporta `mergedAt=2026-12-25T15:58:26Z`; el hash de merge confirmado es `845ed78`.
- L6. Revisión documental del checkout actual: el README en `845ed78` ya distinguía la lista JSON por offset del CSV completo, y el ejemplo actual hace explícita esa diferencia; L2 no conserva la ruta, línea ni comentario literal para atribuir el finding a uno de esos textos. `d5de057` solo normalizó la redacción y no es evidencia de runner. No se reproduce una contradicción documental de paginación, pero tampoco hay evidencia de aceptación runtime. Los otros siete findings conservan las aceptaciones focalizadas indicadas en la tabla como pendientes; no se infiere que falte implementación ni se cierra T4.
