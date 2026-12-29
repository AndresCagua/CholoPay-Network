# Phase 21 — Trazabilidad reciente y producto P2
Fuente: solicitud del usuario y `docs/spec-pending-work.md`.
Alcance: reconciliar evidencia documental reciente y avanzar P2 desde la frontera de producto sin afirmar ledger receptor completo.

## Specs

1. **S1 — Solicitud del usuario:**
   > vamos con estos dos " 1. Cerrar la trazabilidad documental de los últimos slices: la matriz todavía tiene algunas referencias históricas como Pendiente y menciona evidencia P9
   >     anterior.
   > 2. Completar P2 desde la perspectiva de producto, principalmente UI y consultas/exportación completa del ledger receptor."

2. **S2 — Límites:** mantener Docker-only, datos sintéticos, PostgreSQL como fuente de verdad y no afirmar dinero real, ordering global, exactly-once, RPO/RTO, SLO/SLI ni exportación que el banco no exponga.

3. **S3 — Trazabilidad:** actualizar referencias a commits y ejecuciones actuales, incluyendo P9 `fe9da02` y la evidencia de los perfiles baseline/2k, sin inventar hashes ni pruebas.

4. **S4 — P2 producto:** implementar solo el siguiente alcance verificable que exista en el código actual para UI y consultas/exportación del receptor; preservar compatibilidad y documentar lo que permanezca parcial.

## Tasks

- T1 [S1-S3] Reconciliar matriz, `spec-pending-work.md`, runbooks y referencias P9 con evidencia actual. Ruta: `docs/` e inventarios documentales. Commit: pendiente.
- T2 [S1-S2] Inspeccionar y definir la frontera P2 producto en UI, consultas y exportación receptoras. Ruta: `web/`, `bank-core/`, `infra/tests/`, contratos. Commit: pendiente.
- T3 [S2-S4] Implementar el alcance producto P2 elegido y su aceptación Docker-only. Ruta: superficies UI/API/test acotadas. Commit: pendiente.
- T4 [S1-S4] Ejecutar verificaciones, actualizar límites, evaluar RDD y registrar commits. Ruta: Docker + Git. Commit: pendiente.

## Log

- L1. Usuario: "procedamos con estos dos \" 1. Cerrar la trazabilidad documental de los últimos slices: la matriz todavía tiene algunas referencias históricas como Pendiente y menciona evidencia P9\n    anterior.\n 2. Completar P2 desde la perspectiva de producto, principalmente UI y consultas/exportación completa del ledger receptor.\""
- L2. T1 reconcilió la matriz y la documentación pendiente con `job-105` para la consulta pública receptora P2 y con `fe9da02`/`job-114` para los perfiles P9 baseline `1000/20` y 2k `2000/20`; el alcance sigue parcial y no afirma UI completa, exportación no expuesta, ordering global ni garantías productivas.
- L3. T2-T3 implementó `GET /v1/accounts/{accountId}/journals/export` como CSV paginado y acotado a la página solicitada, reutilizando autorización y consulta PostgreSQL. `job-4` pasó el rebuild de `bank-core-sierra`, los tests Maven y Phase 20 E2E; la ruta rechaza el bearer bancario como token de cliente. UI autenticada completa y exportación completa del ledger permanecen fuera de alcance.
- L4. Usuario: "porfa dale hasta terminar P2"
- L5. Se reabre P2 para completar la superficie de producto verificable: UI autenticada receptora y exportación/consultas completas solo hasta donde existan fuentes públicas y límites demostrables.
- L6. La UI Sierra fue ampliada con cuenta/token sintéticos, balance, journals paginados, manejo de errores y descarga CSV cliente que recorre todas las páginas públicas disponibles; conserva transferencias de solo lectura. El build Docker y la aceptación final quedan pendientes de observar.
- L7. La review detectó y se corrigió que el fixture sintético ignoraba tokens incorrectos y podía mezclar otra cuenta con journals Sierra. `receiver-read-model.ts` ahora valida token y cuenta fail-closed; `job-7` pasó el build Docker y la review `review-dfa6e3d830507713` fue aprobada con acknowledgement completado.
