# Phase 23 — P3 payment-intent bearer separation
Fuente: issue #3 y `odd/tasks/phase-19-banking-public-apis.md`.
Alcance: separar el bearer administrativo del bearer de cliente en consulta y refund públicos de payment intents.

## Specs

1. **S1 — Issue:** `fix(p3): separate payment-intent customer bearer` (`Closes #3`).
2. **S2 — Autorización:** `GET /v1/payment-intents/{paymentIntentId}` y `POST /v1/payment-intents/{paymentIntentId}/refunds` rechazan `BANK_API_TOKEN` y aceptan bearer de cliente sintético.
3. **S3 — Preservación:** la creación legacy continúa requiriendo `BANK_API_TOKEN`; idempotencia, full-only refunds y contratos actuales permanecen sin cambios.
4. **S4 — Boundary P3:** completar la separación customer/admin en la superficie pública relacionada, incluyendo `POST /v1/transfers/internal` como ruta exclusivamente administrativa y esquemas OpenAPI explícitos; no implementar `/v1/transfers/interbank`.
5. **S5 — Límites:** sin OAuth/OIDC, JWT, PKCE, mTLS/TLS, migraciones, ledger, settlement, dinero real ni nuevos endpoints.
6. **S6 — Verificación:** checks MockMvc/OpenAPI Docker-only y review RDD aplicable antes de la PR.

## Tasks

- T1 [S1-S3,S5-S6] Endurecer `ObligationPaymentController` y cubrir consulta/refund. Ruta: bank-core. Commit: 3bb2fdb.
- T2 [S4,S6] Proteger `POST /v1/transfers/internal`, corregir esquemas de seguridad OpenAPI y cubrir la matriz sin implementar interbank. Ruta: bank-core + api + tests. Commit: pendiente.
- T3 [S1-S6] Ejecutar checks, review, commit, push y PR vinculada a issue #3. Ruta: Docker + GitHub. Commit: pendiente.

## Log

- L1. Issue #3 fue creado para el slice payment-intent bearer y aprobado automáticamente porque corresponde a una funcionalidad autorizada por el usuario.
- L2. Regla operativa confirmada: issue creado por el agente para una funcionalidad ya autorizada recibe `status:approved` automáticamente antes de crear la rama.
- L3. Rama activa: `feat/p3-payment-intent-bearer`.
- L4. Worker implementó el rechazo de `BANK_API_TOKEN` en consulta/refund customer-scoped y añadió preservación de bearer cliente/creación administrativa. Docker MockMvc: 7 tests, 0 fallos; suite completa del controlador: 32 tests, 0 fallos; `git diff --check` pasó.
- L5. El usuario autorizó reformular slices para agrupar avances coherentes; se amplió este slice al boundary customer/admin P3: proteger `POST /v1/transfers/internal` y explicitar esquemas OpenAPI, sin implementar `/v1/transfers/interbank` ni mezclar ledger/settlement.
- L6. La expansión pasó Docker MockMvc de `TransferControllerTest` y validación OpenAPI T4c; `git diff --check` pasó. La revisión CodeRabbit queda pendiente por el límite temporal del servicio.
