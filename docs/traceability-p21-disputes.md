# Trazabilidad P21

Issue #39

| Requisito | Artefactos | Verificación |
|---|---|---|
| Servicio independiente + estados | `disputes/app.py`, Compose | HTTP lifecycle tests |
| Persistencia / roles | migración V1, `DisputeStore` | acceptance restart, replay, DDL refusal |
| Autorización, paginación, CSV | HTTP handler, OpenAPI | unit + Docker HTTP assertions |
| Readiness y métricas | `/health/*`, `/metrics` | outage recovery + observability markers |
| Educación sintética | README, ADR, examples | límites explícitos y no integración a ledger |
