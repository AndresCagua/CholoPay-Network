# Estructura de la billetera CholoPay

Esta es una estructura mínima de billetera Flutter para la Fase 4 T2/T3. Usa datos sintéticos locales y tipados para una sesión de billetera, cuentas, CholoKeys, cargas útiles QR de CholoPay, transferencias, movimientos y confirmación de pagador/beneficiario.

El formato QR es propiedad de CholoPay y está versionado. **No es compatible con Pix**, y esta estructura no afirma compatibilidad con redes externas.

La aplicación no accede directamente a bases de datos ni contiene secretos. La confirmación es únicamente local: una confirmación repetida reproduce la transferencia existente usando su clave de idempotencia contractual sin crear un segundo identificador de transferencia. Los resultados son proyecciones de UI de solo lectura.

## Obligaciones participant-scoped

`lib/obligations_client.dart` separa la interfaz `ObligationsClient` del transporte HTTP. `HttpObligationsClient` recibe URI configurables para gateway (consulta) y bank-core (inicio de pago), y un transporte inyectable para probar sin red real:

- `GET /v1/participants/{participantId}/obligations`
- `POST /v1/participants/{participantId}/obligations/{obligationId}/payment-intents` (bank-core participant-scoped; envía `service`, `invoiceId`, `amount`, `currency`, `sourceAccountId` UUID sintético y la clave de idempotencia)

La UI usa fixtures sintéticos por defecto y conserva estados explícitos de carga, error y vacío. El cliente solo usa APIs HTTP participant-scoped; no accede a bases, credenciales ni secretos. Las pruebas reemplazan el transporte por un fake o usan `SyntheticObligationsClient`.

## Pagos CholoKey/QR con token de cliente

El recorrido QR queda deshabilitado si la billetera no se compila con un origen de API. Configúralo con `--dart-define=CHOLONET_WALLET_API_BASE_URL=<origen>`; ese origen debe exponer `/api/v1/accounts` y `/api/v1/qr/payments` y reenviar ambas rutas a bank-core. La billetera agrega `/api` al origen configurado. No uses un endpoint ni token administrativo.

El cliente pide un bearer de cliente en la UI, carga sus cuentas desde `GET /api/v1/accounts` y permite elegir una cuenta propia. El bearer se mantiene en memoria de la pantalla. Para pagar, pega un payload CholoPay QR versionado y, solo para un QR estático, ingresa el importe; el cliente llama `POST /api/v1/qr/payments` con `Idempotency-Key`. No se abre la cámara. Si el resultado es incierto, el reintento conserva cuenta, payload, importe y clave; una respuesta definitiva de rechazo permite empezar una solicitud nueva.

La respuesta se valida antes de actualizar la pantalla: exige identificadores, un importe positivo, `USD` y un estado conocido. Un `COMPLETED` solo se considera pago local completado cuando incluye `journal_id`; `PENDING` y `CREDIT_PENDING` se muestran como pendientes, `UNKNOWN_PENDING_RECONCILIATION` como pendiente de conciliación y `REJECTED` como rechazo, nunca como pendiente. `SETTLED` se muestra como estado informado, sin convertirlo en una afirmación de liquidación. Ningún código HTTP se interpreta como prueba de liquidación. El cliente rechaza antes de enviar un importe suministrado no positivo. Si la respuesta es inválida o incierta, se conserva payload, cuenta, importe y la misma clave de idempotencia para reconciliar sin repetir efectos. Los QR y tokens de las pruebas son sintéticos; la billetera no accede a PostgreSQL ni incorpora un token administrativo.

## Comprobaciones únicamente mediante Docker

Ejecuta desde `mobile/wallet` (el equipo anfitrión no necesita un SDK de Flutter):

```sh
docker build -t cholopay-wallet:test .
docker run --rm cholopay-wallet:test flutter test
docker run --rm cholopay-wallet:test flutter analyze
```

La imagen usa `ghcr.io/cirruslabs/flutter:3.24.5` y ejecuta todos los comandos de Flutter dentro de Docker.
