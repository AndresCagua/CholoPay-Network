# Esqueleto de red CholoNet — Fase 2

Este servicio Go es el primer corte de la red central. Actualmente solo expone endpoints de actividad/disponibilidad y una máquina de estados de transferencias probada. **No** escribe asientos de liquidación, resuelve CholoKeys, accede a tablas bancarias ni afirma que una transferencia esté liquidada.

Construye y prueba únicamente mediante Docker desde la raíz del repositorio:

```bash
docker compose --env-file infra/config.env.template -f infra/compose.yaml --profile network-test run --rm network-test
```

La imagen de ejecución es distroless y se comunica únicamente en la red Compose. De forma predeterminada no se publica ningún puerto al host.

La creación legacy de instrucciones en `POST /internal/v1/transfers` rechaza temporalmente las solicitudes que incluyan `protocol_version`, `source_account_id` o `payment_fingerprint`: esos campos pertenecen al protocolo QR interbancario aún no implementado y no se deben descartar silenciosamente. Este rechazo no autentica al participante ni cubre otras rutas de ingreso; no constituye evidencia de liquidación ni habilita captura.

## Vínculos QR en preparación

`POST /internal/v1/qr-instructions` registra únicamente una declaración durable de vínculo, aislada de `transfer_instruction`. No crea una instrucción liquidable ni demuestra propiedad de cuenta, reserva, captura o liquidación. Su respuesta `202` y estado `BINDING_RECORDED` no son confirmación de pago.

La configuración de `QR_INSTRUCTION_PARTICIPANT_TOKENS` es fail-closed: si falta o es inválida, se rechazan claim, evidencia y liquidación. `POST /internal/v1/settlements` exige el bearer exclusivo del participante fuente indicado en el cuerpo y verifica la coincidencia antes de tocar journal o saldos. Para el claim QR, configurar el mapa como objeto JSON con UUID canónico de participante como clave y bearer exclusivo como valor; por ejemplo, `{"00000000-0000-4000-8000-000000000101":"synthetic-token-for-testing-only"}`. Los valores deben tener al menos 16 caracteres, ser distintos y mantenerse secretos; una configuración ausente, inválida o con valores duplicados rechaza la solicitud. La petición usa `Authorization: Bearer <token>` y el UUID de origen debe coincidir con ese token. El transporte local Compose no ofrece TLS: no usar este mecanismo fuera de un entorno aislado y protegido. No usar el ejemplo como credencial real.

El JSON exige `protocol_version` (`p22-qr-v1`), `transfer_id`, `idempotency_key`, `source_participant_id`, `destination_participant_id`, `source_account_id`, `destination_account_id`, `clearing_account_id`, `amount_minor`, `currency` (`USD`), `payment_fingerprint` (64 caracteres hexadecimales minúsculos) y `correlation_id`. Un replay idéntico retorna el mismo resultado; un cambio bajo la misma clave o transferencia retorna `409`. Este registro es un primer paso y no habilita el resto del protocolo financiero. `POST /internal/v1/qr-instruction-links` es la operación versionada separada: con el bearer del participante origen valida el claim existente y materializa atómicamente `transfer_instruction` más un vínculo QR inmutable. El replay idéntico conserva el resultado y los conflictos se rechazan antes de efectos; no reserva, captura, liquida ni entrega fondos.

`GET /internal/v1/settlements/{transfer_id}/evidence` consulta, con el token del participante origen, un journal central ya confirmado que coincida con ese vínculo persistido en participante, destino, cuentas, importe, moneda y correlación. Al liquidar una transferencia con claim, el mismo commit persiste en el journal la cuenta origen y huella del claim; si sus identidades o datos económicos no coinciden con la instrucción de liquidación, no se escribe journal ni se alteran saldos centrales. Los journals QR históricos se completan solo si el claim y todos los campos económicos persistidos coinciden exactamente; un retry QR se resuelve por `transfer_id` estable, aunque cambie la idempotency key interna de liquidación. Esto solo vincula los valores al journal: no demuestra que la cuenta pertenezca al cliente ni que el banco haya reservado o debitado fondos. Solo se publica cuando ambas filas son visibles en PostgreSQL; por tanto, `journal_created_at` es el timestamp del registro comprometido, no un instante de commit separado. La respuesta reporta `SETTLED_JOURNAL_COMMITTED` y `payer_capture: NOT_PROVEN`. No existe aún un flujo público que cree la instrucción de red a partir de este claim; sin vínculo y journal coincidentes la consulta es `404`. Captura/entrega no deben inferirse de esta respuesta. Aunque la liquidación central puede quedar `SETTLED` antes de captura, una instrucción QR materializada no puede crear ni aplicar entrega receptora mientras no exista evidencia durable de captura; las entregas legacy conservan su recorrido existente.

## P17 — auditoría del directorio

El historial interno del directorio tiene consulta JSON paginada y exportación CSV. Ambas rutas requieren bearer de operador y permanecen privadas en Compose. Los datos son sintéticos y respaldados por el historial PostgreSQL; no constituyen un archivo de auditoría productivo.
