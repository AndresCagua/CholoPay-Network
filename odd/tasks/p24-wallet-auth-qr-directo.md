# P24 — Wallet autenticada y QR directo

Estado: **planificado, no implementado**. Es el siguiente slice de wallet después de [P23](p23-issue-43.md); comenzar sobre un P23 integrado y verificado, sin mezclar sus cambios pendientes.
Objetivo: que un cliente autenticado pueda identificar su cuenta, revisar y pagar un QR sin escribir un token ni confundir un pago pendiente con uno confirmado.
Referencia visual elegida: [03 — QR directo](../../mobile/wallet/design/cholopay-wallet/03-qr-directo.html). [Notas de UX](../../mobile/wallet/design/cholopay-wallet/MEJORAS-UX.md). El HTML es una guía visual, no una API ni una fuente de datos reales.

## Specs

- **S1. Dirección visual e idioma.** «El 3 me gustó pero eso si, elimina cualquier voseo argentino, el proyecto es español neutro.» Usar el prototipo 03 como referencia, no las otras propuestas. Aplicar español neutro en etiquetas, errores, documentación y estados visibles.
- **S2. Autenticación en lugar de entrada manual.** «eso de que se ponga el token tambien esta mal, xq un usuario no digita el token, digita su numero de cuenta o con la autenticacion ya se obtiene un token». Eliminar el campo «Token de cliente» y el paso manual «Cargar mis cuentas» del recorrido. El número de cuenta no autentica ni autoriza; la app obtiene la sesión mediante el inicio de sesión.
- **S3. Diseño y funcionalidad de extremo a extremo.** «en un slice odd el que le siga en prioridad coloca todo eso, del diseño pero no solo el diseño si no la funcionalidad que debe de arreglar xq el token no se debe de escribir. todo lo tecnico». La entrega de P24 incluye sesión, cuentas, preparación y revisión QR, envío y estado real; no se acepta solo un cambio de estilo ni un login simulado que desbloquee datos.

- **S4. Sesiones web.** «esa logica tambien aplicala a todas las interfaces web»; «el token no se debe de escribir». Aplicar la política de autenticación real y manejo seguro de sesión a las interfaces web, preservando la separación de roles y las autorizaciones de sus operaciones.

## Punto de partida

| Superficie | Qué confirmar al iniciar T1 |
| --- | --- |
| `mobile/wallet/lib/main.dart`, `cholokey_payment_client.dart` | La wallet solicita un bearer manual y lo envía con las peticiones. Preservar la seguridad del reintento y eliminar el paso manual. |
| `bank-core/.../api/PublicAccountController.java`, `api/bank.openapi.yaml` | El alta de clientes sintéticos de P23 puede devolver un bearer administrado; eso no es un login de usuario. Conservar la distinción entre cliente, operador, banco y red. |
| `api/bank.openapi.yaml`, `docs/architecture/p22-qr-interbank-protocol.md` | Verificar los contratos ya integrados de `/v1/accounts`, `/v1/qr/verify` y `/v1/qr/payments`, y su semántica local/interbancaria. No duplicar el motor de pagos. |
| `infra/wallet-proxy.py`, `infra/compose.wallet.yaml`, `mobile/wallet/README.md` | El proxy es un punto de entrada de desarrollo. Revisar su allowlist final y documentar una configuración reproducible de wallet, banco e identidad. |

## Diseño técnico de P24

### 1. Identidad y ciclo de sesión

- **Ruta de implementación:** integrar un proveedor OIDC configurable mediante bibliotecas establecidas, Authorization Code con PKCE en el navegador del sistema y callback registrado para Android. La wallet es un cliente público: sin secreto de cliente en el APK, sin WebView de credenciales y sin copiar tokens. La persona se autentica con su credencial en el proveedor; no es necesario pedir el número de cuenta en la wallet. Los datos de prueba y el proveedor local solo se habilitan en desarrollo.
- **Contrato con el banco:** enviar el *access token*, no el ID token. Validar el token con el soporte estándar de servidor de recursos conforme a la configuración del proveedor (emisor, audiencia del banco, firma y vigencia). Resolver la identidad desde un vínculo persistente `(issuer, subject) → cliente y participante bancarios`, aprovisionado por el banco mediante un canal administrativo autorizado. Una identidad sin vínculo, deshabilitada o de otro participante no recibe cuentas. No vincular por número de cuenta, correo ni un identificador que envíe la app. Auditar el alta del vínculo sin registrar credenciales.
- **Límites:** las rutas de wallet autorizan por identidad de cliente y comprueban titularidad en el servidor en cada operación. No aceptar tokens de administración, de red ni de QR owner como sesión. Si P23 conserva un bearer sintético para consumidores existentes, mantenerlo explícitamente separado y fuera del perfil/rutas de wallet productiva; no usarlo como alternativa tras un error OIDC. Evitar cambios de contrato innecesarios para otros consumidores.
- **Estados de Flutter:** `sin sesión → autenticando → autenticada → vencida`. Obtener o renovar la sesión con la biblioteca según la política del proveedor. Access token en memoria; si se conserva un refresh token, usar almacenamiento seguro de Android y eliminarlo al cerrar sesión. Si la renovación falla, volver al inicio de sesión sin volver a pedir un bearer ni reenviar automáticamente un pago incierto. Redactar tokens de logs, analítica, mensajes de error y diagnósticos. Usar TLS fuera de perfiles locales aislados.
- **Arranque reproducible:** documentar cómo configurar emisor, audiencia, ID público, URI de retorno y vincular dos identidades de desarrollo a clientes distintos. Adjuntar configuración de desarrollo sin secretos productivos ni credenciales incrustadas en el APK. El proxy solo permite rutas públicas necesarias para el flujo; rechaza rutas administrativas e internas.

### 2. Home y preparación de QR

- **Home:** jerarquía y paleta del artboard 03 (oscuro, tarjeta violeta, CTA «Pegar código QR», cuenta de origen debajo, pendientes en segundo plano). Consultar las cuentas automáticamente al entrar; mostrar alias o identificador enmascarado, moneda y saldo disponible. Diferenciar carga, error con reintento y ausencia de cuentas; no mostrar saldos inventados ni habilitar pago sin una cuenta válida. Si hay varias, permitir cambiarla y actualizar la revisión. Conservar la sección de pendientes y su comportamiento existente, sin mezclarla con la autorización de una cuenta cliente.
- **Entrada y vista previa:** pegar el código QR CholoKey real en P24; no presentar un lector de cámara inexistente. Verificar el QR sin reservar, consumir ni crear un pago. Reutilizar `/v1/qr/verify` si el contrato integrado admite una vista previa segura para clientes autenticados; si no, documentar en OpenAPI y exponer `POST /v1/qr/payment-previews` customer-scoped. Esa vista previa devuelve los datos verificables para revisar: destinatario o clave enmascarada, banco, moneda, tipo de QR, importe cuando es fijo y referencia si existe. Resolver con la autoridad del banco, no confiar en etiquetas del payload ni inventar un destinatario. Si no hay datos verificables, no habilitar la confirmación.
- **Revisión:** QR dinámico con importe fijo: dejarlo de solo lectura. QR estático sin importe: pedir un valor positivo con la precisión de la moneda, conservar unidades menores según el contrato y validar en el servidor. Mostrar destinatario, banco, importe/moneda y cuenta de origen antes de confirmar. Editar el QR, la cuenta o el importe invalida la revisión anterior. El servidor vuelve a validar al enviar; la vista previa no autoriza ni garantiza el pago.

### 3. Envío, reintentos y estado

- Al confirmar, llamar a `POST /v1/qr/payments` con la sesión de cliente, cuenta autorizada y `Idempotency-Key` estable para ese intento. Bloquear doble envío y no cambiar los datos del intento tras un resultado incierto. Conservar el contexto mínimo para recuperar el intento tras reinicio, expiración de sesión o respuesta perdida; aislarlo por identidad y no guardar credenciales con él. Si se necesita guardar un payload para reproducir la misma operación, usar almacenamiento seguro.
- Mostrar el estado que informe el banco: `COMPLETED` solo con evidencia exigida por el contrato; `PENDING` como «Pendiente», no «Pago completado»; rechazo terminal solo si el banco lo confirma. Para timeout o respuesta ambigua mostrar «No se pudo confirmar el estado». Reanudar tras autenticar a la **misma identidad** y consultar el estado por el mecanismo autorizado de P23; si no existe una consulta apta para wallet, ofrecer únicamente el replay de la misma petición y clave. No liberar fondos ni iniciar otro intento desde ese estado. Ningún cambio en settlement, journal, reservas o delivery de P23 salvo la integración contractual imprescindible de este slice.
- Evitar texto simulado, datos de ejemplo y errores crudos del backend en la APK. Mantener foco, lectura por accesibilidad, controles táctiles y reflujo en pantallas estrechas; no depender del color para distinguir estados.

## Tasks

- **T1 · S2–S3 · Integración banco/identidad · pendiente · commit: —** Acordar con los contratos integrados de P23 la validación OIDC, la vinculación autorizado-cliente y el perfil reproducible; proteger rutas de wallet, actualizar OpenAPI y probar ambos clientes. **Riesgo: 2 (autenticación y autorización).**
- **T2 · S1–S2 · Sesión y home Flutter · pendiente · commit: —** Integrar login real y ciclo de sesión, retirar entrada manual de token, cargar cuentas y llevar el artboard 03 a Flutter en español neutro. Depende de T1. **Riesgo: 2 (sesión y almacenamiento).**
- **T3 · S1–S3 · Vista previa, revisión y envío · pendiente · commit: —** Reusar o implementar el contrato de vista previa, estados QR estático/dinámico y confirmación desde la cuenta autorizada. Depende de T1 y T2. **Riesgos: 2 y 3 (autorización y contrato QR).**
- **T4 · S2–S3 · Recuperación y aceptación · pendiente · commit: —** Completar recuperación segura, verificar el recorrido en Android y documentar el arranque, la API y las pruebas. Depende de T3. **Riesgos: 2 y 4 (sesión y duplicación).**

- **T5 · S2–S4 · Sesiones web · pendiente · commit: —** Aplicar la autenticación y el manejo seguro de tokens a todas las interfaces web pertinentes, con pruebas de acceso, expiración y aislamiento de roles. Depende de T1. **Riesgo: 2 (autenticación y autorización).**
- **T6 · S1–S4 · Integración y entrega · pendiente · commit: —** Verificar aceptación integral, registrar evidencias, publicar una PR vinculada a #46 y solicitar una revisión manual de CodeRabbit después del último commit. No hacer merge.

## Verificación y criterio de cierre

| Evidencia | Resultado observable requerido |
| --- | --- |
| Banco y proxy: pruebas de contrato e integración | Una identidad válida ve solo sus cuentas. Ausencia de sesión, token vencido o para otro emisor/audiencia, identidad sin vínculo, número de cuenta sin autenticación, credenciales de operador y cuenta ajena no dan acceso ni producen pagos. Las rutas internas/administrativas no quedan expuestas por el proxy. |
| Vista previa local e interbancaria | Un preview válido devuelve los datos revisables sin consumo, reserva, transferencia ni movimiento de saldo, comprobado por interfaces autorizadas. QR inválido, expirado o destinatario no verificable bloquea confirmación. El importe dinámico no se cambia; el QR estático requiere un importe válido. |
| Flutter: `flutter analyze` y `flutter test` desde `mobile/wallet` | Login, cancelación, vencimiento y salida tienen estados claros. No hay input de token. Se distinguen cuentas cargando, sin cuentas y error. Se verifica revisión, confirmación, estado pendiente y uso de la misma clave en reintento. |
| Recorrido Android con backend e identidad de desarrollo | Desde una instalación limpia: iniciar sesión en el navegador, volver a la app, ver cuentas propias, preparar un QR real de prueba, revisar y confirmar. Registrar evidencia del resultado sin exponer tokens. Probar dos clientes y comprobar que el segundo no ve ni reanuda intentos del primero. |
| Respuesta perdida y doble toque | El doble toque no crea un segundo envío. Tras pérdida de respuesta, vencimiento o reapertura, no aparece éxito falso; el reintento autorizado produce a lo sumo un efecto con la clave original. Correr las suites bank-core/contrato/QR aplicables de P23 con sus comandos vigentes. |
| Revisión visual | Comparar el home implementado con el [artboard 03](../../mobile/wallet/design/cholopay-wallet/03-qr-directo.html) en un Android real o emulado, incluyendo pantalla estrecha, texto ampliado y estados vacío/error. Revisar español neutro y capturas sin datos sensibles. |

**Fuera de alcance:** implementar el escáner con cámara, rediseñar la red o el motor de liquidación, publicar el APK, elegir o habilitar un proveedor productivo y modificar las otras dos direcciones visuales más allá de normalizar el idioma.

**Instrucción de ejecución:** «Implementa P24 según `odd/tasks/p24-wallet-auth-qr-directo.md`, de T1 a T4, después de integrar P23. Usa el artboard 03 como referencia visual y demuestra el recorrido completo con autenticación real de desarrollo y sin entrada de tokens».

## Log

- **L1 (solicitud):** «El 3 me gustó pero eso si, elimina cualquier voseo argentino, el proyecto es español neutro. Mira entiende lo que te voy a pedir, en un slice odd el que le siga en prioridad, coloca todo eso del diseño pero no solo el diseño si no también la funcionalidad que debe de arreglar, xq el token no se debe de escribir, todo lo tecnico si me explico. para que yo le pueda decir a una IA, implementa el slice X y lo haga».
- **L2 (prioridad):** P23 sigue en curso al redactar este slice. Se registra P24 como sucesor de wallet sin modificar el documento ni la implementación de P23.
- **L3 (evidencia inicial):** en P23 la app pide un bearer de cliente, y el aprovisionamiento sintético no es inicio de sesión. P24 especifica el camino de identidad y no acredita ningún cambio a Flutter o al banco hasta que se implemente y se verifique.
- **L4 (solicitud):** «listo compa vamos con un nuevo flujo, el flujo debes saberlo de memoria xq te lo he repetido 1 millon de veces, pero te lo repito, abres una issue con el
 slice 24 que corresponde apruebas la issue para que puedas avanzar, solucionas todos los temas de la issue, creas un PR y comiteas todo, cuando hayas comiteado
 el ultimo commit disparas de manera manual la revisión de codeRabit y alli paras. Ahora en el slice 24 hay algo que debes agregar, alli te indica como se debe
 tratar el tema de los tokens en la apk verdad, pues esa logica tambien aplicala a todas las interfaces web, si mal no estoy para todo este trabajo creas una
 rama nueva, pilas muevete desde main que es la mas actualizada».
- **L5:** Issue #46 creada y aprobada; rama `feat/p24-issue-46` creada desde `main` `c4e5a2eff54a04489a346b958a455b6139b588c5`. Se recuperaron copias de los artefactos P24 desde el stash sin eliminarlo. `infra/compose.yaml` del worktree original se conserva sin cambios.
- **Entrega:** una sola PR solicitada por el usuario; previsión mayor de 400 líneas autoradas, frontera completa T1–T6; commits por unidad con pruebas y documentación. No mergear.
