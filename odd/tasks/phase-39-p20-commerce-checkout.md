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
- T4 — Verificación posterior: aceptada en el escenario sintético de #58. Siete recorridos runtime pasaron; el hallazgo editorial es coherente en el checkout y conserva su límite de atribución histórica. Véase el [registro de aceptación](p20-commerce-acceptance.md).

| Finding de L2 | Estado documentado en el checkout | Evidencia y límites de aceptación |
|---|---|---|
| Pérdida de estado si falla la restauración | Demostrado en base nueva y transición V1 sintética. | `P20 STARTUP STATE LOAD FAILURE PASS` y `P20 RESTORE/OUTAGE PASS`: el proceso sale al fallar la carga; el arranque posterior recupera el mismo estado, incluido el inventario leído por HTTP. No es restauración desde backup. |
| Respuesta exitosa/en memoria cuando falla PostgreSQL | Demostrado. | `P20 DATABASE OUTAGE PASS`: la mutación devuelve 503 y no altera la lectura; después de recuperar, el snapshot sigue igual. |
| Mutaciones locales sin rollback | Demostrado con fallo controlado de actualización en PostgreSQL desechable. | `P20 TRANSACTION ROLLBACK PASS`: HTTP 503 y comparación exacta antes/después de la lectura y del snapshot. |
| Offset inválido | Demostrado por HTTP. | `P20 READ PAGINATION PASS`: límites y offsets inválidos rechazados; páginas válidas sin omisiones ni duplicados. |
| README describe incorrectamente la paginación | El README de PR #38 ya distinguía lista JSON por offset de CSV completo y coincide con `api/commerce.openapi.yaml`; los ejemplos actuales también lo explicitan. L2 no conserva el comentario literal ni su ruta/línea, así que no puede atribuirse una corrección concreta a ese finding. No hay contradicción de paginación reproducible en los documentos actuales. | La parte documental se considera coherente en el checkout, sin afirmar qué comentario exacto la originó; no prueba comportamiento runtime. La evidencia runtime de paginación se registra en la fila de offset. |
| Aceptación sin replay, lectura y exportación funcionales | Demostrado por HTTP. | `P20 READ REPLAY AND CSV PASS` y `P20 CHECKOUT DURABLE PASS`: replay sin duplicación, IDs/cantidad/encabezados CSV y replay tras reinicio sin cambio en el snapshot. |
| Token de lectura público | Demostrado para listados de órdenes y exportación CSV. | `P20 READ AUTHORIZATION PASS`: sin token o con uno inválido, 401; el token configurado permite leer y las solicitudes no mutan las órdenes. |
| Rol/credenciales DB compartidos | Separación verificada en PostgreSQL nuevo y con estado V1. | `P20 MIGRATOR DDL PASS`, `P20 ROLE SEPARATION PASS` (`42501`) y `P20 LEGACY V1 TRANSITION PASS`: conexión, DML previsto y credenciales diferenciadas. |

## Log
- L1: Implementa issue #37 P20 de checkout durable sintético de commerce, verifica en Docker, crea PR y dispara revisión manual.
- L2: CodeRabbit PR #38 informó riesgo de pérdida de estado si falla restauración, éxito en memoria ante fallo DB, mutaciones locales sin rollback, offset inválido, README engañoso de paginación, aceptación sin replay/lectura/export funcional, token de lectura público y rol/credenciales DB compartidos. Correcciones deben preservar scope P20.
- L3. **Estado fusionado:** PR #38 fusionada el 2026-12-24T01:55:33Z. La implementación está en main. Los hallazgos de revisión pendientes según L2 requieren verificación adicional antes de considerar P20 completamente aceptada.
- L4. El checkout actual confirma el merge de PR #38 en `845ed78`; no se ejecutó ni se encontró en esta reconciliación evidencia posterior que cierre cada finding de L2. T4 permanece abierta como verificación, no como solicitud de implementación.
- L5. Corrección del timestamp de L3: el registro actual de GitHub para PR #38 reporta `mergedAt=2026-12-25T15:58:26Z`; el hash de merge confirmado es `845ed78`.
- L6. Revisión documental del checkout actual: el README en `845ed78` ya distinguía la lista JSON por offset del CSV completo, y el ejemplo actual hace explícita esa diferencia; L2 no conserva la ruta, línea ni comentario literal para atribuir el finding a uno de esos textos. `d5de057` solo normalizó la redacción y no es evidencia de runner. No se reproduce una contradicción documental de paginación, pero tampoco hay evidencia de aceptación runtime. Los otros siete findings conservan las aceptaciones focalizadas indicadas en la tabla como pendientes; no se infiere que falte implementación ni se cierra T4.
- L7. #58: `bash infra/tests/p20_commerce_acceptance.sh` salió 0 y emitió `P20 T4 ACCEPTANCE PASS`; los siete escenarios runtime quedaron verificados con los límites de la tabla. El cierre global D1 no se decide aquí.
