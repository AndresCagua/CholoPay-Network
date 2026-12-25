# Correcciones de review de PR #42
Issue #41 · Rama `feat/p22-ui-wallet-journeys` · Base de correcciones `f76cdbf`.
Leer hasta `## Log` antes de trabajar; conservar pruebas, documentación y ejecución Docker.

## Specs
1. **S1 — Reviews:** «solucionas las reviews, comitea, mergeas, cierras esa PR». Validar todos los hallazgos de CodeRabbit de PR #42, corregir los confirmados y explicar los descartados con evidencia.
2. **S2 — Límites previos:** «Ejecutar builds, migraciones, servicios y acceptance dentro de Docker.»; «no publicar puertos por defecto». Autenticación customer-scoped, datos sintéticos y sin cambios injustificados de semántica financiera.
3. **S3 — Pagos:** «Autorizar el protocolo financiero completo»: «Ampliar esta PR para implementar y verificar reserva, liquidación, captura y reconciliación entre bancos antes del merge.» La review identifica validación de QR en banco incorrecto, receptor remoto, replay, identidad del payload y pagos locales; cubrir con pruebas reales entre bases aisladas y conservar la wallet sin token admin.
4. **S4 — Interfaces:** Corregir hallazgos confirmados de respuestas truncadas, carga asíncrona, paginación, montos, journals y reintentos conservando aislamiento e idempotencia.
5. **S5 — Seguridad:** Corregir exposición de endpoints internos por proxies y verificación de QR que consume antes del pago; verificar autorización y ausencia de efectos indebidos.

## Tasks
- T1 S1, S2, S4: Corregir clientes e interfaces web Costa, Sierra y Oriente, con pruebas Docker. Ruta: worker. Commit: pendiente.
- T2 S1, S2, S4: Corregir estado asíncrono y reintentos de wallet; pruebas Flutter Docker. Ruta: worker. Commit: `453f46c`; verificación independiente y review nativa aprobadas.
- T3 S1-S3, S5: Corregir autenticación y límites internos. Ruta: inline. Commit parcial: `043a699` y `2d23f33`; verificación independiente pendiente. Risk: items 2 y 3.
- T6 S1-S3, S5: Definir identidad estable, estados y fronteras del protocolo QR entre bancos. Ruta: inline. Diseño propuesto en `docs/architecture/p22-qr-interbank-protocol.md`; sometido a desafío de supuestos y lectura estructural. Commit: pendiente. Risk: items 1, 2, 3 y 4.
- T7 S1-S3, S5: Implementar reserva, captura, liberación y consulta idempotentes en banco pagador. Ruta: según dependencias. Commit: pendiente. Risk: items 1, 2, 3 y 4.
- T8 S1-S3, S5: Orquestar reserva, liquidación, captura y entrega con identidad estable y resultados inciertos explícitos. Ruta: según dependencias. Commit: pendiente. Risk: items 1, 2, 3 y 4.
- T9 S1-S3, S5: Coordinar QR en banco propietario, pago local y replay sin consumo indebido. Ruta: según dependencias. Commit: pendiente. Risk: items 1, 2, 3 y 4.
- T10 S1-S3, S5: Reconciliar evidencia entre bancos/red y verificar recorrido real con fallos y replay en bases aisladas. Ruta: según dependencias. Commit: pendiente. Risk: items 1, 2, 3 y 4.
- T4 S1, S2: Corregir contrato OpenAPI y documentación operativa; verificaciones Docker. Ruta: inline. Pruebas RED/GREEN observadas; commit: pendiente.
- T5 S1-S5: Verificación independiente, aceptación integral, responder hallazgos y completar merge si no quedan bloqueos. Ruta: verificador. Commit: pendiente.

## Log
- L1: «Listo compa ya estan las reviews de code rabbit en la PR, vamos con el flujo completo como ya lo sabes de memoria, solucionas las reviews, comitea, mergeas, cierras esa PR, creas una nueva issue GRANDE, solucionas la issue, creas la PR comiteas (los commits que sean necesarios y en el ultimo), disparas las reviews de codeRabbit de manera manual».
- L2: «dejo a tu mejor criterio que podria ejecutarse ahorita de todo lo que falta».
- L3: Review `6510695963`, 15 comentarios inline `5057430782`–`5057430838`, más hallazgos de arquitectura: QR/receptor aislados entre bancos, replay, exposición proxy de ruta interna y consumo desde verify. La evaluación inicial es evidencia de investigación, no prueba funcional. No mergear hasta verificar los hallazgos aplicables.
- L4: T4 RED: test OpenAPI falló al exigir tipo `[string, null]` y Compose config falló con `CHOLONET_HMAC_SECRET` vacío. GREEN: test OpenAPI en Docker pasó, `docker compose ... config --quiet` pasó con secreto sintético explícito y `git diff --check` pasó. Documentación actualizada en el runbook y tres README.
- L5: T2 commit `453f46c`: 20 tests Flutter y analyze pasaron en Docker; verificador independiente confirmó S1/S2/S4 y review nativa aprobó/acknowledged (`review-8047d4a6c0807395`).
- L6: Primer corte de T3 en `043a699`: orden interna autenticada con firma y clientes P7/Kafka actualizados. RED 202 sin firma frente a 401 esperado; GREEN local Docker 2/2 y P7 aislado, más creación por cliente Kafka firmado. Review nativa aprobó/acknowledged (`review-fab5cbb6b5f239a3`); dos findings informativos sobre duplicación y normalización UUID. Verificación independiente P7 pasó, pero probe de controlador retornó 1 sin diagnóstico disponible y queda pendiente.
- L7: El usuario eligió «Autorizar el protocolo financiero completo»: «Ampliar esta PR para implementar y verificar reserva, liquidación, captura y reconciliación entre bancos antes del merge.» Esto amplía expresamente el límite anterior de no cambiar semántica financiera. Las bases de emisor, receptor y red son independientes; no afirmar atomicidad distribuida.
- L8: Proxies RED: Costa exponía ruta interna con 405. Tras restringir las rutas permitidas, aceptación P22 Docker pasó en los tres bancos; no cubre por sí sola carreras de navegador ni QR entre bancos. Commit `2d23f33`, review nativa aprobó/acknowledged `review-75de594a5f91f7c8`; verificador independiente confirmó aceptación de candidato y baseline. URLs codificadas revisadas estructuralmente, no probadas en runtime.
- L9: T9 parcial, commit `08a719a`: verificar un QR dinámico no lo consume. RED reproducido 409 en segunda consulta; GREEN Docker 9/9 incluye verificar dos veces y verificar antes del pago; OpenAPI pasa. Verificación independiente del commit 9/9 y review nativa `review-70529aa76ba5c932` aprobada/acknowledged. El flujo QR entre bancos continúa pendiente.
- L10: Diseño propuesto de T6 documentado y contrastado contra ADR 0006. El desafío independiente identificó el riesgo de abonar antes de capturar; el diseño exige evidencia durable de captura antes de entrega y completion, clearing local del pagador y evidencia de liquidación/rechazo serializada. `git diff --check` y estructura del documento verificados; no constituye implementación ni evidencia de funcionamiento.
