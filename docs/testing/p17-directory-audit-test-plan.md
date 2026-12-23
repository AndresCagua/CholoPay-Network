# Plan de pruebas P17

| Regla | Evidencia |
|---|---|
| autorización fail-closed | pruebas HTTP 401 sin bearer |
| paginación | offset/limit acotados y `has_more` |
| exportación | CSV con encabezado estable |
| durabilidad | migración/index y aceptación Docker |
| outage | error controlado durante indisponibilidad |
| observabilidad | contadores del servicio network |
