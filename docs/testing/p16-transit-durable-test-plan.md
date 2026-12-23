# Plan de pruebas P16

| Regla | Evidencia |
|---|---|
| esquema durable | migrator y readiness con `durable=true` |
| reinicio | restart del servicio y consulta de readiness/estado |
| idempotencia | misma clave devuelve el mismo intent |
| replay | mismo evento devuelve el mismo resultado |
| observabilidad | endpoint interno `/metrics` |
| aislamiento | Compose sin `ports` |

Todos los casos usan datos sintéticos y corren dentro de Docker.
