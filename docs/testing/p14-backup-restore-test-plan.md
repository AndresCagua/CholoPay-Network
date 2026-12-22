# Plan de pruebas P14

- Crear backup de `webhook-db` con `pg_dump` custom.
- Verificar checksum antes de restaurar.
- Restaurar en `webhook_restore_check` y comprobar que el esquema puede abrirse.
- Modificar una copia del dump y comprobar rechazo sin restore exitoso.
- Repetir P9/P10/P11/P12/P13 como regresión.

Todos los pasos corren dentro de Docker y usan datos sintéticos.
