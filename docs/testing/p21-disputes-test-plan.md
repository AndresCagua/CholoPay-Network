# Plan de pruebas P21

| Contrato | Prueba pública | Evidencia esperada |
|---|---|---|
| Idempotencia de creación | Repetir POST con misma clave y cuerpo | 201 y luego 200, mismo case ID, un solo evento inicial |
| Namespaces de idempotencia | Clave de creación igual al prefijo derivado de transición | Ambas operaciones se procesan una vez, sin 409 cruzado |
| Commit ambiguo | Simular commit durable cuyo acuse se pierde | 503 inicial; lectura y retry recargan estado confirmado y conservan el mismo ID |
| Fórmulas CSV | Crear texto que comienza con `=` y exportar | CSV antepone apóstrofo, detalle conserva valor original |
| Lectura concurrente | Leer durante persistencia fallida | Listado/detalle solo observa snapshot confirmado |
| Transición auditable | Motivo vacío y luego transición válida | 400 sin cambio; 200 con actor, reason y evidencia en evento nuevo |
| Grafo de estados | Reabrir un estado terminal o transición no permitida | 409 `{error,message}` |
| Autorización | GET sin bearer | 401 `{error,message}` |
| Paginación/exportación | Dos casos, páginas limit=1 y CSV offset=1 | `has_more` correcto, cursor continuo y CSV con fila esperada |
| Persistencia | Crear y transicionar, reiniciar servicio | ID, estado, eventos y replay conservados |
| Outage | Detener PostgreSQL | readiness 503; al volver DB y reiniciar, estado recuperado |
| Privilegio runtime | Intentar DDL con rol de aplicación | DDL rechazado |
