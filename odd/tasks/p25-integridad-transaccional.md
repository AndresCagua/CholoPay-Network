# P25 — Integridad transaccional y recuperación operativa
Issue: https://github.com/AndresCagua/CholoPay-Network/issues/55 · Base: `c20b37a` · Datos exclusivamente sintéticos.

## Specs

- **S1 — Identidad y concurrencia.** «Dos solicitudes equivalentes con la misma clave producen una sola operación económica, antes y después de reiniciar». «Cambiar importe o destinatario con la misma clave devuelve el conflicto establecido por el contrato, o uno documentado si no existe». Verificar que el titular y el participante delimitan el ámbito de la clave.
- **S2 — Contención.** «Con saldo para uno solo y claves distintas, como máximo uno reserva o debita». Sin saldo negativo o efectos económicos secundarios; verificar las invariantes contables.
- **S3 — Recuperación.** «Un timeout no se interpreta por sí solo como fracaso, liquidación ni autorización para liberar fondos». Cubrir ventanas antes y después de la confirmación central y comprobar recuperación tras reinicio.
- **S4 — Conciliación.** «Comprobar en origen, destino y una cuenta ajena el importe, moneda, saldos, movimientos, reservas y estado de liquidación». La entrega repetida no duplica abonos.
- **S5 — Cierre.** Demostrar autorización, conservar los controles de #49 y documentar una aceptación reproducible y sus límites. Resolver hallazgos corroborados de severidad alta o crítica dentro del alcance. No usar datos reales ni afirmar aptitud regulatoria o ausencia absoluta de vulnerabilidades.

## Tasks

- **T1 · S1 · Pruebas concurrentes de replay y conflicto · verificado: banco 5/5, aceptación real Costa–Sierra y Costa–Oriente 2/2 · commits: `9bef3cd` (integración bancaria), `256b84d` (aceptación entre bancos).** La comprobación posterior a reinicio y la autorización se completan en T3 y T4.
- **T2 · S2/S4 · Ejercitar fondos disputados e invariantes de reservas y ledger · verificado: un único pago capturado, rechazo 422 del otro, conservación de los saldos observados · commit: véase el corte de contención de fondos.**
- **T3 · S3/S4 · Ejercitar pérdida de respuesta, reinicio y conciliación observable · pending · commit: —.**
- **T4 · S5 · Consolidar controles defensivos, ejecución reproducible y verificación independiente · pending · commit: —.**

## Log

- **L1:** Solicitud de una entrega amplia que demuestre un comportamiento de pagos comparable al de un entorno de producción para el alcance ensayado, siguiendo las convenciones del repositorio. Preservar la restricción de datos sintéticos.
- **L2:** El contraste de #49 frente a `main` (`c20b37a`) confirmó evidencia de replay secuencial, recuperación y contabilidad en escenarios concretos, pero no estableció concurrencia del mismo pago, contención de saldo de cliente ni recuperación tras reinicio en todas las fronteras. No se confirmó ningún defecto nuevo mediante esa lectura.
- **L3:** La integración HTTP de un `bank-core` con PostgreSQL sintético, en red Docker interna sin puertos publicados, pasó 5/5 sin omisiones. El mismo pago QR remoto presentado simultáneamente conserva transferencia y evento, deja una sola reserva y mantiene los saldos esperados. La reutilización de la clave con importe distinto devuelve `409 idempotency_conflict`, sin alterar el saldo ni el estado de la reserva. La frontera remota de esta clase está simulada; la aceptación entre bancos reales en Compose es distinta y sigue pendiente.
- **L4:** La suite Maven estándar de `bank-core` en contenedor sin red terminó con 103 pruebas aprobadas, 2 omitidas por configuración y 0 fallos. Este resultado no sustituye la aceptación interbancaria activada explícitamente.
- **L5:** La aceptación en Compose aislado ejecutó los dos casos reales y falló: Costa llegó a `CAPTURED` y a un saldo disponible de 750, pero Sierra y Oriente permanecieron en 0. Se detectó una inconsistencia entre los valores sintéticos de firma de Network y los configurados en los bancos. Se alinearon únicamente en el fixture temporal y se lanzó una nueva ejecución; aún no se atribuye el fallo a la configuración hasta observar el resultado.
- **L6:** La repetición del mismo candidato con rutas y valores sintéticos alineados salió con 2/2, cero fallos u omisiones. En cada destino los dos POST concurrentes conservaron la identidad de transferencia; se observó captura, liquidación central y un único abono. Respuestas `409 idempotency_conflict` para los cambios de importe y destinatario conservaron el saldo original y el saldo cero de la cuenta ajena. No se modificó código de los servicios. Se verificó que no quedaron contenedores, redes ni volúmenes del proyecto aislado.
- **L7:** La aceptación dedicada de T1/T2 ejecutó 3/3 sin fallos ni omisiones. Dos pagos de 700 centavos USD con claves y destinos distintos compitieron por 1000 centavos en Costa. Uno fue capturado, el otro recibió `422 insufficient_funds`; el origen conservó 300 centavos contables y disponibles, y los destinos quedaron en 700 y 0. La suma observada permaneció en 1000 centavos; se comprobó la limpieza del proyecto aislado.
