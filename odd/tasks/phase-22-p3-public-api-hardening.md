# Phase 22 — P3 public API hardening
Fuente: issue #1 y `odd/tasks/phase-19-banking-public-apis.md`.
Alcance: cerrar la separación sintética entre bearer administrativo bancario y bearer de cliente en CholoKey, sin ampliar autenticación productiva.

## Specs

1. **S1 — Issue:** `feat(p3): complete synthetic banking public APIs` (`Closes #1`).
2. **S2 — Slice:** customer-scoped CholoKey routes must reject `BANK_API_TOKEN` and preserve valid customer bearer behavior; public QR verification remains public.
3. **S3 — Límites:** no OAuth/OIDC, JWT productivo, mTLS/TLS, migraciones, ledger, balances, payment intents, refunds, transferencias, ordering ni dinero real.
4. **S4 — Verificación:** tests MockMvc y checks Docker-only/Maven disponibles; conservar contratos de error existentes.

## Tasks

- T1 [S1-S4] Endurecer `CholoKeyController` y cubrir rutas customer-scoped. Ruta: bank-core. Commit: pendiente.
- T2 [S1-S4] Ejecutar checks, review, commit, push y PR vinculada a issue #1. Ruta: Docker + GitHub. Commit: pendiente.

## Log

- L1. Usuario: "vamos a continuar con el siguiente punto, pero de ahora en adelante vamos a trabajar de la siguiente forma xq estoy usando coderabbit en github, necesito que crees una rama nueva por cada implementacion de slice/ funcionalidad y cuando ya este realmente terminado todo hagas una PR y la subas a github para que coderabbit automaticamente lo revise"
- L2. Usuario: "apruebalo pues cabron, necesito que el flujo de coderabit avance"
- L3. Issue #1 fue creado y aprobado con etiqueta `status:approved`; rama activa: `feat/p3-public-banking-apis`.
- L4. El worker endureció `CholoKeyController`: creación, lectura, lifecycle y QR customer-scoped rechazan `BANK_API_TOKEN`, mientras `/v1/qr/verify` permanece público. MockMvc enfocado pasó dentro de Docker; Maven host no está instalado.
