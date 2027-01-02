Fuente P19, issue #35.

## Specs

1. "Agregar consultas paginadas de cuentas públicas, balances y journal por participante."
2. "Exponer exportación CSV interna de evidencia de ledger y respuestas `{error,message}`."
3. "Validar bearer de cliente y autorización por participante sin enumeración entre bancos."

## Tasks

- T1: índices, headers y pruebas; integrado en PR #36 (`384ba9e`), sin SHA individual atribuido a T1.
- T2: Docker, aceptación y documentación; integrado en PR #36 (`384ba9e`), sin SHA individual atribuido a T2.

## Log

- L1. P19: lectura pública durable de cuentas y evidencia de ledger sintético.
- L2. **Estado fusionado:** PR #36 fusionada el 2026-12-24T00:48:15Z. La implementación está en main. La aceptación Docker pasó con marcadores P19 LEDGER READ PASS, P19 PAGINATION PASS, P19 EXPORT PASS, P19 AUTHORIZATION PASS.
- L3. El checkout actual confirma el merge de PR #36 en `384ba9e`. L2 conserva los cuatro marcadores de aceptación; este registro no incluye run ID ni salida íntegra del runner y no se repitió la aceptación en la reconciliación documental.
- L4. Corrección del timestamp de L2: el registro actual de GitHub para PR #36 reporta `mergedAt=2026-12-24T01:41:39Z`; el hash de merge confirmado es `384ba9e`.
