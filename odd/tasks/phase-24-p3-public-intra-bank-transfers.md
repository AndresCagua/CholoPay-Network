# Phase 24 — P3 public intra-bank transfers
Fuente: issue #5 y `spec.md`.
Alcance: agregar una operación sintética customer-scoped para transferencias intra-bancarias, usando el ledger existente sin implementar interbank ni settlement.

## Specs

1. **S1 — Issue:** `feat(p3): add customer-scoped public intra-bank transfers` (`Closes #5`).
2. **S2 — Autorización:** `POST /v1/transfers` usa bearer de cliente sintético; rechaza `BANK_API_TOKEN`, tokens ausentes/malformados y cuentas de otro cliente/participante.
3. **S3 — Ledger:** una transferencia válida debita y acredita atómicamente, crea un journal balanceado y preserva balances/movements existentes.
4. **S4 — Validación:** rechaza fondos insuficientes, amount no positivo, moneda inválida, misma cuenta e idempotencia conflictiva sin mutación parcial.
5. **S5 — Idempotencia:** mismo key + payload repite el efecto sin duplicarlo; mismo key + payload distinto devuelve conflicto.
6. **S6 — Contrato:** OpenAPI documenta bearer cliente, request/response, idempotencia y Problem Details.
7. **S7 — Límites:** sin interbank, settlement, receiver delivery, reconciliation, CholoKey, QR, payment intents, UI, OAuth/OIDC, dinero real ni garantías productivas.

## Tasks

- T1 [S1-S7] Implementar endpoint customer-scoped reutilizando mecánica transaccional existente y tests de controlador/servicio. Ruta: bank-core. Commit: pendiente.
- T2 [S1-S7] Actualizar OpenAPI y ejecutar integración/aceptación Docker. Ruta: api + infra/tests. Commit: pendiente.
- T3 [S1-S7] Review RDD, commit, push, PR y CodeRabbit. Ruta: Docker + GitHub. Commit: pendiente.

## Log

- L1. Issue #5 creado para la siguiente funcionalidad autorizada y pendiente de etiqueta automática `status:approved`.
- L2. Regla operativa: un issue creado por el agente para una funcionalidad ya autorizada recibe `status:approved` automáticamente antes de crear la rama.
- L3. Implementación completa en superficies autorizadas: `PublicTransferController`, ownership transaccional en `JdbcInternalTransferService`, protección por token hash/participant, `AccountNotAccessibleException`, tests de controller/integración, OpenAPI y validación infra.
- L4. Verificación: focused Docker `PublicTransferControllerTest` pasó; suite `bank-core-test --build` pasó; `bank-openapi-test` pasó con `OpenAPI T4c contract validation passed`; `git diff --check` pasó. No hay commit todavía.
- L5. CodeRabbit detectó y se corrigieron provisioning de cuenta, aislamiento de idempotencia, correlation/replay, malformed requests y cleanup. La review RDD posterior detuvo por una preocupación conceptual de migración de claves namespaced; el usuario autorizó waiver explícito porque la ruta pública es nueva y no existían claves públicas históricas.
