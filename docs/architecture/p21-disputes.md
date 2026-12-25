# Arquitectura P21 — disputas sintéticas

El servicio `disputes` es un bounded context Docker independiente. Casos, claves de replay e historial de eventos se guardan juntos en un snapshot JSONB PostgreSQL para que cada respuesta exitosa de mutación corresponda a una escritura durable cuando DB está configurada. El arranque falla cerrado si no puede restaurar el snapshot.

Los eventos conservan el estado anterior/nuevo, actor, razón y evidencia declarada. El historial se expone junto al caso; no se aceptan operaciones que editen eventos anteriores. El servicio no consulta ni escribe en commerce o ledger y solo almacena una referencia sintética de checkout.
