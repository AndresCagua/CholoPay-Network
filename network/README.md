# Esqueleto de red CholoNet — Fase 2

Este servicio Go es el primer corte de la red central. Actualmente solo expone endpoints de actividad/disponibilidad y una máquina de estados de transferencias probada. **No** escribe asientos de liquidación, resuelve CholoKeys, accede a tablas bancarias ni afirma que una transferencia esté liquidada.

Construye y prueba únicamente mediante Docker desde la raíz del repositorio:

```bash
docker compose --env-file infra/config.env.template -f infra/compose.yaml --profile network-test run --rm network-test
```

La imagen de ejecución es distroless y se comunica únicamente en la red Compose. De forma predeterminada no se publica ningún puerto al host.

La creación legacy de instrucciones en `POST /internal/v1/transfers` rechaza temporalmente las solicitudes que incluyan `protocol_version`, `source_account_id` o `payment_fingerprint`: esos campos pertenecen al protocolo QR interbancario aún no implementado y no se deben descartar silenciosamente. Este rechazo no autentica al participante ni cubre otras rutas de ingreso; no constituye evidencia de liquidación ni habilita captura.

## P17 — auditoría del directorio

El historial interno del directorio tiene consulta JSON paginada y exportación CSV. Ambas rutas requieren bearer de operador y permanecen privadas en Compose. Los datos son sintéticos y respaldados por el historial PostgreSQL; no constituyen un archivo de auditoría productivo.
