# P21 — ciclo durable de disputas sintéticas
Issue #39 · Rama `feat/p21-durable-disputes` · Slice aprobado para el laboratorio educativo.

## Specs
1. `Agregar un servicio aislado disputes de laboratorio que registre casos sintéticos vinculados a referencias de checkout (sin mutar el ledger ni contactar redes externas).`
2. `Implementar creación idempotente, estados OPEN, EVIDENCE_REQUIRED, UNDER_REVIEW, RESOLVED_CUSTOMER y RESOLVED_MERCHANT, transición con actor/razón y evidencia inmutable, historial auditable, lectura paginada y export CSV con autorización fail-closed.`
3. `Persistir en PostgreSQL con migración versionada, readiness/metrics y recuperación tras reinicio/outage.`
4. `Incluir OpenAPI, ADR, runbook, trazabilidad y aceptación Docker que pruebe los flujos HTTP y la recuperación.`
5. `Slice cohesivo grande de 20–30 archivos. Issue, commits y PR en español. Verificación dentro de Docker. Tras crear la PR, disparar una única review manual de CodeRabbit y detener el flujo.`
6. `Mantener exactamente los límites educativos del repositorio: datos sintéticos, sin dinero real, sin exactly-once, ordering global, HA, PITR/WAL, RPO/RTO ni TLS/mTLS productivo. No modificar webhooks, transit, directory, reconciliation, ledger público ni commerce P20.`

## Tasks
- T1 S1-S3: API, lifecycle, persistence and contract tests; inline; commit `7d1b4e2`.
- T2 S2-S4: auth, audit, pagination, export and observability; inline; commits `7d1b4e2`, `42520ce`.
- T3 S3-S5: Docker acceptance, OpenAPI and docs; inline; commit `42520ce`.
- T4 S1-S5: address PR #40 review findings: isolate idempotency namespaces, lock and reconcile confirmed snapshots before reads, neutralize CSV formulas, safely handle DB credentials, isolate acceptance projects and strengthen DDL/recovery checks; inline; Risk: item 1, 2, 4; commit `11a6c94`.

## Log
- L2: Issue #39 P21 creada con aprobación explícita del usuario para implementación; scope excluye dominios cerrados y mantiene límites sintéticos.
- L3: Five HTTP contract tests pass in the Docker test image; acceptance emitted all seven P21 PASS markers, including outage/restart/replay and runtime DDL denial. 20 files, 691 insertions in the total slice.
- L4: CodeRabbit PR #40 found namespace collision between create/transition idempotency, uncommitted state exposure in reads, CSV formula injection, unsafe SQL and URI password encoding, shared acceptance project cleanup, missing PostgreSQL wait, permissive DDL-failure assertion, missing detail route in OpenAPI, and runbook access/foreground guidance. Correct valid findings; no second CodeRabbit review on this candidate.
- L5: T4 committed as `11a6c94`. Nine Dockerized contract tests passed, including ambiguous-commit read reconciliation and concurrent failed-write visibility. Docker acceptance passed all seven P21 markers with an externally set shared compose name and a DB password containing quote and percent. `git diff --check` passed.
- L6. **Estado fusionado:** PR #40 fusionada el 2026-12-25T16:09:11Z. La implementación está en main. Los hallazgos de revisión fueron corregidos según T4. La aceptación Docker pasó con 7 marcadores PASS.
- L7. Corrección del timestamp de L6: el registro actual de GitHub para PR #40 reporta `mergedAt=2026-12-25T16:39:18Z`, merge commit `f605a030175e3a5b292f757e5cb44507ef5b8da8`. L5 conserva nueve pruebas de contrato y siete marcadores PASS; no se reejecutó en esta reconciliación documental.
