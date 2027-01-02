Fuente de verdad P18, issue #33.

## Specs

1. **S1:** "Persistir ejecuciones y diferencias de reconciliación en PostgreSQL con migración versionada."
2. **S2:** "Agregar endpoints internos paginados para resumen, diferencias y exportación CSV."
3. **S3:** "Aplicar bearer de operador exclusivo, respuestas JSON `{error,message}` y límites de paginación."

## Tasks

- T1 (S1-S3): endpoints, consultas e índices; integrado en PR #34 (`2db7a81`), sin SHA individual atribuido a T1.
- T2 (S1-S3): pruebas, aceptación y documentación; integrado en PR #34 (`2db7a81`), sin SHA individual atribuido a T2.

## Log

- L1. "P18: evidencia durable y consulta operativa de reconciliación"
- L2. **Estado fusionado:** PR #34 fusionada el 2026-12-23T23:17:22Z. La implementación está en main. La aceptación Docker pasó con marcadores P18 RECONCILIATION EVIDENCE PASS, P18 PAGINATION PASS, P18 EXPORT PASS, P18 AUTHORIZATION PASS.
- L3. El checkout actual confirma el merge de PR #34 en `2db7a81`. L2 conserva los cuatro marcadores de aceptación; este registro no incluye run ID ni salida íntegra del runner y no se repitió la aceptación en la reconciliación documental.
- L4. Corrección del timestamp de L2: el registro actual de GitHub para PR #34 reporta `mergedAt=2026-12-24T00:27:08Z`; el hash de merge confirmado es `2db7a81`.
