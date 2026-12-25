# Runbook P20

Levantar con `docker compose -f commerce/compose.yaml up --build`. Validar `/health/ready`, `/metrics`, autorización bearer, export CSV y reinicio de `commerce`. Detener `commerce-db` para comprobar 503 y volver a iniciarla antes de reiniciar commerce.
