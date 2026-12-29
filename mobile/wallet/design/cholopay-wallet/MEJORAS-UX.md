# CholoPay: iniciar sesión, elegir cuenta y pagar

**Elimina el campo «Token de cliente» de la billetera de producción.** La persona inicia sesión; la app obtiene y administra la sesión en segundo plano. Si el banco permite iniciar con el número de cuenta, el número sirve para identificarla, **no** para autenticar a su titular. La titularidad se verifica con el mecanismo que defina el banco.

## Flujo propuesto

1. **Iniciar sesión.** Si no hay una sesión vigente, abrir el flujo de autenticación definido por el banco. Pedir el número de cuenta solo si es un identificador admitido y completar la verificación correspondiente. No pedir tokens para copiar y pegar.
2. **Mostrar mis cuentas.** Consultar las cuentas asociadas a la sesión. Mostrar alias, últimos cuatro dígitos, moneda y saldo disponible; si hay más de una, permitir elegir la cuenta de origen. No mostrar un saldo de cero si la consulta falló.
3. **Preparar el pago.** La APK actual permite pegar el contenido QR. Si más adelante se incorpora cámara, sumar «Escanear QR» y mantener la entrada manual como alternativa. Pedir el importe solo si el QR no lo trae; no permitir modificar el importe de un QR que ya lo fija.
4. **Revisar y confirmar.** Mostrar destinatario, cuenta de origen, moneda e importe antes del envío. Si la app todavía no tiene un mecanismo autorizado para resolver el destinatario, no inventar ese dato: la revisión con destinatario verificado es un requisito de integración.
5. **Mostrar el estado informado.** «Pendiente» no significa «liquidado». Si la respuesta quedó incierta, no ofrecer otro pago como si nada hubiera pasado: recuperar el estado o conservar el intento para el reintento controlado.

## Cómo llevarlo a Flutter

| Área | Cambio propuesto |
| --- | --- |
| Sesión | Separar la pantalla de inicio de sesión de `WalletShell`. El flujo de autenticación entrega la sesión a una capa que la comparte con los clientes API. No incorporar un login ficticio ni inferir credenciales del número de cuenta. |
| Token | Adjuntarlo a las peticiones según el contrato del banco. No mostrarlo, registrarlo ni recogerlo por formularios. Definir vencimiento, renovación y cierre de sesión; si la persistencia es necesaria, usar almacenamiento seguro de la plataforma según la política del proveedor y no preferencias en texto plano. |
| Cuentas | Reemplazar «Cargar mis cuentas» (`lib/main.dart`) por una consulta al entrar con sesión válida. Mostrar carga, error recuperable y ausencia real de cuentas como estados diferentes. No dar por hecho que el cliente API actual ya soporta login o renovación. |
| QR y pendientes | Separar el pago en preparar, revisar y estado; mantener pendientes como sección que se pueda consultar sin iniciar un pago. Mostrar errores concretos sin exponer respuestas internas del servidor. |
| Sesión vencida durante un pago | Pedir iniciar sesión nuevamente cuando corresponda. Si un envío ya se intentó y su resultado es incierto, preservar el contexto y reconciliar antes de permitir un segundo envío; mantener la clave de idempotencia para el mismo intento según el contrato actual. |

## Dirección elegida y alternativas

| Prototipo | Conviene si… |
| --- | --- |
| [Verde cotidiano](01-verde-cotidiano.html) | La billetera sirve tanto para consultar saldo como para pagar. |
| [Libro de cuentas](02-libro-de-cuentas.html) | Lo más importante es ver vencimientos y cuánto queda por pagar. |
| [QR directo](03-qr-directo.html) | Dirección elegida para P24: el pago QR tiene prioridad y la cuenta de origen queda visible. |

En los tres HTML la sesión, el saldo, los vencimientos y los pagos son ficticios. Para probar el flujo: abre el pago QR, elige **Usar QR de ejemplo**, revisa y simula el envío. Las maquetas no solicitan datos reales ni llaman al backend.

La especificación ejecutable está en [P24 — Wallet autenticada y QR directo](../../../../odd/tasks/p24-wallet-auth-qr-directo.md).

## Criterios para implementar

- [ ] Ningún flujo de usuario pide, muestra ni registra el token.
- [ ] El número de cuenta, si se pide, no basta para acceder a saldos ni iniciar pagos.
- [ ] Tras autenticarse, aparecen solo las cuentas autorizadas; carga, error y ausencia de cuentas son distinguibles.
- [ ] Antes de confirmar, se ven los datos del pago; si el resultado queda incierto, no se habilita un segundo envío independiente.
- [ ] La pantalla nunca presenta un pago pendiente como liquidado.
