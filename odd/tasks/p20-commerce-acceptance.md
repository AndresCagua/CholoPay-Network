# P20 T4 — aceptación posterior de Commerce
Issue #58 · Continuación de `phase-39-p20-commerce-checkout.md`, T4; no duplica P20.
Alcance: Docker aislado y datos sintéticos. No decide el cierre global ni acredita preparación para producción.

## Specs

- S1 — Fallo de restauración: partir de estado sintético persistido, provocar la falla controlada y comprobar tras recuperar y reiniciar que no se perdió ni se publicó estado parcial.
- S2 — Indisponibilidad de PostgreSQL: una mutación rechazada no devuelve éxito ni aparece solamente en memoria; comprobar lecturas y persistencia tras la recuperación.
- S3 — Rollback: un fallo controlado antes del commit no deja la mutación visible ni durable.
- S4 — Paginación: probar límites de `limit`/`offset`, incluyendo los negativos, con el resultado del contrato y sin órdenes omitidas o duplicadas entre páginas válidas.
- S5 — Replay, lectura y CSV: verificar con la misma clave e IDs sintéticos que el replay no duplica el estado, y cotejar registros, cantidad y encabezados de CSV con los datos persistidos.
- S6 — Autorización de lectura: sin credencial, con credencial inválida y con credencial sintética configurada; solo la última permite la lectura autorizada, sin mutación ni credencial predeterminada aceptada.
- S7 — Roles PostgreSQL: verificar privilegios efectivos y separación de administrador, migrador y runtime; demostrar que runtime puede hacer su trabajo y no tiene privilegios DDL.
- S8 — Ejecutar el runner documentado con resultados individuales, código de salida verificable y limpieza aislada. Actualizar la T4 existente, el plan de pruebas y la matriz de trazabilidad; no cerrar un escenario sin evidencia.
- S9 — Registrar el hallazgo editorial histórico como límite de trazabilidad: confirmar la distinción actual entre JSON paginado y CSV completo, sin atribuir una corrección a un comentario que no se conserva.

## Tasks

- T1 [S4–S6] Aceptación de lecturas, replay, paginación, exportación y autorización. Ruta: runner/sonda Docker. Commit: `04e5921`.
- T2 [S1–S3,S7] Aceptación de persistencia, recuperación, rollback y privilegios efectivos. Ruta: Docker y PostgreSQL desechable. Risk: item 2 (cambio de privilegios). Commit: `5df5ee7`.
- T3 [S8–S9] Integrar runner, verificar en Docker y registrar evidencia por escenario en las fuentes existentes. Ruta: runner, documentación y verificación independiente. Commit: unidad de integración de #58 que incorpora L5.

## Log

- L1. Requisitos técnicos de #58: reproducir aceptación focalizada de P20 T4 sobre datos sintéticos; corregir solo defectos demostrados dentro del contrato vigente y publicar una PR verificable. Los registros contienen resultados técnicos, no prompts, mensajes privados ni credenciales.
- L2. T1 (S4–S6): la regresión sintética detectó en RED que el probe aceptaba una mutación oculta por un 401. Al capturar el estado previo a las denegaciones, la suite focalizada pasó 3/3. El probe HTTP real pasó autorización, paginación y replay/CSV en un Commerce Docker aislado; se eliminaron contenedores, red y volumen. La restauración y los privilegios se verifican en T2.
- L3. T2 (S1–S3, S7): la configuración inicial no tenía login migrador y permitía omitir la credencial runtime. Compose ahora falla sin esta credencial y el bootstrap exige tres contraseñas diferentes. `bash infra/tests/p20_commerce_recovery_acceptance.sh` y su variante `--upgrade` terminaron 0; comprobaron la transición de V1 con datos, migrador autenticado, denegación DDL de runtime (`42501`), rollback HTTP 503 sin mutación durable o visible, y fallo de restauración controlado seguido de recuperación. ShellCheck en Docker, `make config` y `make smoke` pasaron. Verificación independiente pendiente.
- L4. El verificador independiente confirmó S1–S3 y S7 en base nueva y transición V1; observó `42501`, `503` y los marcadores de recuperación/rollback. La revisión nativa `review-5ef8f13c89327ad6` cerró aprobada sobre el árbol de T2; el cambio posterior de títulos no alteró los árboles de T1/T2.
- L5. T3: `bash infra/tests/p20_commerce_acceptance.sh` terminó 0 con `P20 T4 ACCEPTANCE PASS`. Confirmó rechazo de arranque por fallo de carga de estado, replay de checkout sin mutación tras reiniciar y autorización en listados/CSV; no es restore desde backup. ShellCheck y `bash -n` pasaron para ambos wrappers. Docker: 3/3 pruebas del probe y 14/14 del componente. El finding editorial conserva el límite histórico de trazabilidad.
