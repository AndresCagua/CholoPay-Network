# Phase 10 — Trazabilidad documental verificable
Fuente: `spec.md`, secciones 13, 14, 15, 16, 26 y 27.
Alcance: consolidar evidencia documental de P1-P9; no implementar OpenTelemetry ni tracing distribuido.

## Specs

1. **S1 — Matriz central:** Crear una matriz `spec.md → tarea ODD → ADR → código → prueba → evidencia Docker → commit → estado → limitación` para los puntos P1-P9.
2. **S2 — Referencias verificables:** Cada fila debe enlazar archivos existentes, comandos o runners reproducibles y evidencia concreta; no declarar `Completado` sin prueba/evidencia.
3. **S3 — Índice documental:** Enlazar desde README la matriz, ADRs, OpenAPI y runbooks; incluir índice de los ADRs existentes.
4. **S4 — Correlación sintética:** Documentar que `event_id`, `transfer_id`, `correlation_id`, `causation_id` y `trace_id` son metadatos contractuales sintéticos; no equivalen a spans ni tracing distribuido.
5. **S5 — Validación Docker-only:** Agregar un validador reproducible que compruebe cobertura P1-P9, referencias existentes, los tres OpenAPI, los ADRs y la exclusión explícita de OpenTelemetry; validar Compose sin puertos publicados por defecto.
6. **S6 — Límites:** No afirmar implementación de OpenTelemetry, W3C traceparent, collectors, Jaeger, SLO/SLI, monitoreo productivo ni evidencia de rendimiento no medida.

## Tasks

- T1 [S1-S4] Crear matriz, índice ADR y enlaces documentales. Ruta: docs/README/adr. Commit: `a98284a`.
- T2 [S5-S6] Crear validador Docker-only de trazabilidad y documentación de ejecución/límites. Ruta: infra/tests/docs. Commit: `a98284a`.
- T3 [S1-S6] Ejecutar checks, crear work unit y evaluar RDD si corresponde. Ruta: Docker + Git. Commit: `a98284a`.
- T4 [S1-S2,S5] Reconciliar el validador de contratos con los nueve OpenAPI 3.1.2 actuales; reemplazar las expectativas obsoletas de 3.1.0/`nullable: true`, conservar la aceptación de `null` y validar sintaxis/esquemas y contratos de los nueve archivos. Estado: aceptada en Docker (#57). Cierre observado: 9/9 contratos, aserciones vigentes y 109 operaciones con inventario de rutas/métodos sin cambios. La corrección se limitó a la estructura de los contratos y a retirar la publicación predeterminada de Compose; no cambió semántica de negocio.

## Log

- L1. El usuario dejó explícitamente el target P9 `sha256:c87793b13eba4d082b9edf6faf65ace7443e09cd63b32adf25c2c62986f42984` sin review por un bloqueo de authority y autorizó continuar con P10.
- L2. La exploración confirmó que P10 requiere una matriz central de trazabilidad documental y que no existe evidencia de tracing distribuido real.
- L3. T1-T2 implementaron `docs/traceability-matrix.md` para P1-P9, `adr/README.md`, enlaces documentales en `README.md` y la actualización de P10 en `docs/spec-pending-work.md`. La matriz conserva commits como `pendiente` cuando no existe un hash verificable y registra los límites de cada punto.
- L4. El validador Docker-only `infra/tests/p10_traceability_check.sh` ejecuta `p10_traceability_check.py` y valida cobertura P1-P9, enlaces existentes, los tres OpenAPI, los 14 ADR existentes, la exclusión explícita de OpenTelemetry/tracing y la configuración Compose predeterminada sin puertos publicados. No modifica runtime ni crea commits.
- L5. La ejecución Docker del validador pasó con `P10 TRACEABILITY PASS: P1-P9, 14 ADRs, 3 OpenAPI, límites de tracing y Compose privado verificados`. El commit del slice es `a98284a` y la review RDD `review-dde11eef11f9ea1d` fue aprobada, acknowledged y burned.
- L6. La reconciliación actual encontró los nueve contratos en OpenAPI 3.1.2. `infra/tests/test_bank_openapi.py` carga y valida YAML/expectativas de banco y red, pero aún exige 3.1.0 y `nullable: true`. El checker histórico P10 solo verifica existencia y enlaces README de `api/bank.openapi.yaml`, `api/network.openapi.yaml` y `api/gateway.openapi.yaml`; no analiza sus esquemas. T4 queda pendiente para actualizar y verificar el alcance; esta documentación no ejecutó validadores.
- L7. Precisión de L4-L5: el marcador histórico “3 OpenAPI verificados” significa que el checker encontró esos tres archivos y sus enlaces en README, no que validó sintaxis ni esquemas. La validación YAML/contractual de `test_bank_openapi.py` solo cubre bank/network y sus assertions están desactualizadas; ningún resultado registrado valida los nueve contratos actuales.
- L8. Issue #57: `git show HEAD:infra/tests/test_bank_openapi.py` ejecutado en Docker dio RED por la expectativa histórica 3.1.0 frente al contrato 3.1.2. `bash infra/tests/p10_traceability_check.sh` ejecutó 5/5 pruebas unitarias nuevas y `test_bank_openapi.py` con GREEN; el inventario confirmó 109 operaciones y rutas/métodos sin cambios. El validador procesó los nueve contratos: `network-directory`, `commerce`, `disputes`, `reconciliation` y `transit` pasaron; `bank` rechazó una propiedad inesperada `inválido o sin vínculo activo`, `network` una propiedad inesperada `inválido o de otro participante`, `gateway` una propiedad inesperada `sin escribir en un ledger.`, y `bank-public-ledger` no resolvió el parámetro de ruta `accountId` en `GET /v1/accounts/{accountId}/journals/export`. No se modificaron contratos; T4 permanece abierta. El comando completo salió 1 porque esos cuatro contratos fallaron y el checker estructural P10 detectó `ports` en la configuración Compose renderizada.
- L9. #57: `bash infra/tests/p10_traceability_check.sh` terminó 0: P1–P9, 24 ADRs, Compose privado, 5/5 pruebas, aserciones bank/network y `OPENAPI CONTRACT PASS: 9 contracts, 109 operations validated`. Se citaron descripciones YAML con comas, se documentó el `accountId` de exportación, se resolvió `Participant` con la respuesta existente y se dejó el puerto de Costa solo en el overlay optativo de wallet.
