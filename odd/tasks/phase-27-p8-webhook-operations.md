# Phase 27 — P8: operación y observabilidad de entregas webhook

Slice funcional amplio para operar y observar el ciclo sintético de entregas webhook después de P7, sin infraestructura distribuida ni garantías productivas.

## Specs

1. "UNA ISSUE GRANDE PARA AVANZAR".
2. Las issues, PR y commits de este slice deben estar en español.
3. La operación de webhooks debe exponer listado paginado, filtros de estado, resumen de DLQ, métricas sintéticas y auditoría de transiciones.
4. Deben preservarse los límites Docker-only, datos sintéticos, memoria local y ausencia de dinero real o entrega externa.

## Tasks

- T1 (S1-S3): Definir contrato público de listado, filtros, paginación, resumen y métricas; commit pendiente.
- T2 (S1-S4): Implementar read model operativo y auditoría acotada de transiciones sin mutaciones implícitas; commit pendiente.
- T3 (S1-S4): Agregar pruebas públicas, OpenAPI, documentación y aceptación Docker; commit pendiente.

## Log

- L1. "Y LA PUTA ISSUE NUEVA QUE TE DIJE QUE HAGAS, UNA ISSUE GRANDE PARA AVANZAR !"
- L2. Se crea este slice amplio inmediatamente después de P7 para operar y observar entregas webhook en una sola PR coherente.
- L3. Se implementa el contrato operativo sintético: lecturas autenticadas con `webhook:read`, filtros deterministas, cursor acotado, resumen DLQ, métricas locales y auditoría limitada de transiciones; todo permanece en memoria, Docker-only y sin entrega externa.
