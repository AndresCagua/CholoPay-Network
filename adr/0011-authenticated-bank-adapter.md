# ADR 0011: adaptador autenticado de CholoNet al banco

- Estado: Aceptado para el slice del adaptador local; mTLS sigue siendo el límite de despliegue
- Fecha: 2026-11-09

## Contexto

CholoNet debe entregar comandos de abono al receptor a un banco específico sin permitir que una persona llamadora no autenticada abone cuentas de clientes. El límite similar a producción requiere mTLS, mientras que la primera integración exclusiva de Docker necesita una comprobación determinista de replay y firma a nivel de aplicación.

## Decisión

El endpoint del banco receptor requiere ambos elementos:

1. **Identidad de transporte:** el límite de despliegue es mTLS entre CholoNet y cada instancia bancaria. La emisión y rotación de certificados y los paquetes de confianza quedan como trabajo de despliegue.
2. **Autenticación de mensajes:** cada comando local del adaptador contiene `X-CholoPay-Request-Timestamp`, `X-CholoPay-Request-Id` y `X-CholoPay-Signature`. La firma es HMAC-SHA256 sobre `timestamp + "." + request_id + "." + canonical payload`, usando un secreto por banco suministrado mediante la configuración de ejecución de Docker. El receptor rechaza firmas ausentes, malformadas, incorrectas o expiradas y recuerda los ID de solicitud durante la ventana de replay.

El banco verifica la firma y registra el ID de solicitud en PostgreSQL antes de invocar la operación. Ese registro es compartido entre réplicas del mismo banco. Un ID ya consumido se rechaza aunque el contenido sea idéntico; si no se puede registrar, no se ejecuta la operación. PostgreSQL es la única referencia de tiempo para admitir y purgar IDs: la marca firmada se admite hasta 300 segundos antes o después del reloj de la base de datos. Los registros se conservan hasta que concluya esa ventana y se purgan en lotes.

Un reintento legítimo se firma con un ID de solicitud nuevo pero conserva el `deliveryId` o la clave de idempotencia de la operación. El inbox devuelve el recibo existente sin volver a abonar. Los secretos nunca aparecen en logs ni archivos del repositorio. La capa HMAC no reemplaza mTLS; protege la integridad de los mensajes y permite pruebas locales deterministas.

## Consecuencias

Actualiza primero CholoNet y cualquier otro emisor de comandos firmados para que generen un ID de solicitud nuevo por intento HTTP; actualiza el banco después. Distintas versiones de estos componentes no deben depender de que un banco actualizado admita IDs de solicitud reutilizados.

El adaptador puede probarse sin proveedores externos de identidad. El despliegue de producción debe agregar validación y rotación de certificados y políticas de red. La pila Docker predeterminada usa secretos sintéticos únicamente en la configuración de pruebas y no publica el endpoint al host.
