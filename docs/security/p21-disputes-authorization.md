# Seguridad P21 — disputas sintéticas

La API falla cerrado: mutaciones, detalle, listado y exportación requieren `DISPUTES_API_TOKEN`, sin valor por defecto. Compose recibe secretos desde el entorno y no publica el servicio en el host. El bootstrap admin solo lo usa PostgreSQL y el migrador; el proceso HTTP usa `disputes_app` con permisos DML limitados a la tabla de estado. El rol runtime no recibe CREATE en schema ni propiedad de la tabla.

Esto es defensa local para un laboratorio Docker; no representa gestión de secretos de producción, TLS/mTLS ni aislamiento multi-tenant. La evidencia y referencias de checkout son sintéticas.
