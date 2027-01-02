# Plan de pruebas P20

## Preconditions y acceptance

Usar un proyecto Compose aislado, órdenes sintéticas conocidas, `COMMERCE_READ_TOKEN` entregado solo por entorno y credenciales DB distintas para admin, migrator y runtime. Registrar el commit, runner, código de salida, parámetros, imagen, logs y datos de prueba. No exponer puertos del servicio al host.

| Finding de la review P20 / precondición | Acción | Resultado esperado | Fallo y evidencia exigida |
|---|---|---|---|
| Estado durable conocido; DB lista | Crear checkout válido, reiniciar `commerce` y volver a consultar orden/intent | El snapshot/resultado durable coincide; la misma clave devuelve el mismo resultado sin segunda orden/intent | Si falla escritura, no responder éxito ni mostrar estado no persistido; comparar API y estado después del reinicio |
| DB detenida antes de una mutación | Crear/confirmar checkout y luego restaurar DB | Respuesta controlada de servicio no disponible; no queda mutación solo en memoria; tras recuperar DB, estado previo sigue coherente | Registrar respuesta, readiness, snapshot/filas y consulta posterior; no tratar respuesta 5xx como transacción financiera fallida sin consultar estado |
| Mutación con fallo de persistencia inducido | Forzar error antes del commit durante update local | Respuesta no exitosa y rollback de snapshot/efectos en memoria; la lectura no publica el cambio rechazado | Comparar lectura y estado durable antes/después, incluyendo reinicio |
| Página sintética disponible | Consultar `limit=1..100`, `offset>=0`, `limit=101` y offset fuera de rango | Página, `next_offset` y `has_more` consistentes; `limit=101` produce el 400 descrito en OpenAPI; offsets inválidos se rechazan o siguen el contrato documentado | Capturar HTTP/schema y comprobar que el cursor/offset no omite ni duplica órdenes |
| Token de lectura configurado; endpoint protegido | Probar ausencia, token inválido y token de entorno válido | Sin/incorrecto se rechaza; correcto permite solo lectura. Ningún token de ejemplo/compartido se presenta como secreto ni como credencial productiva | Registrar esquema OpenAPI, respuesta de cada caso y configuración sin revelar valor de token |
| Órdenes disponibles y exportación CSV | Consultar una página JSON y el endpoint CSV | CSV entrega el alcance que declara el contrato/README; la exportación actual es total, sin `limit/offset`, con `X-Has-More: false` | Comparar IDs/cantidad/headers con la fuente sintética; no documentar CSV paginado si la API no lo ofrece |
| Roles DB separados | Intentar DDL con el usuario runtime y leer/escribir dentro de sus privilegios previstos | DDL rechazado; runtime conserva solo permisos `SELECT`, `INSERT`, `UPDATE` requeridos sobre `commerce_state` | `current_user`, grants y resultado de DDL del runner; nunca usar la credencial admin para representar runtime |

La aceptación Docker existente cubre checkout sintético, idempotencia, autorización de lecturas, paginación, CSV, readiness, métricas y outage. **La tarea ODD P20 T4 sigue abierta** hasta que cada finding de L2 tenga un resultado/evidencia de este tipo; este plan no afirma que ya se ejecutó ni que los findings estén corregidos.
