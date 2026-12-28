# P22: protocolo propuesto para pagos QR entre bancos

**Estado: diseño de trabajo; el vínculo versionado QR está implementado, pero captura, liberación y delivery gating permanecen fuera de este slice.** Un pago entre bancos requiere evidencia durable separada del banco pagador, CholoNet y el banco receptor. Ningún HTTP exitoso ni transacción local demuestra por sí solo que las tres bases hayan confirmado. Este diseño desarrolla el ADR 0006; no afirma liquidación real ni atomicidad distribuida.

## Identidad y límites

| Propietario | Identidad y evidencia requerida | Efecto local |
|---|---|---|
| Banco receptor / emisor del QR | Identidad del QR, participante, cuenta, huella del payload y operación de pago | Validar el QR propio y asociar su uso a una operación estable. Verificar sin pagar no lo consume. |
| Banco pagador | Identidad de pago customer-scoped, `transfer_id`, clave y huella que incluye cuenta, importe y QR completo | Reservar fondos; capturar una sola vez después de comprobar la liquidación; liberar únicamente con evidencia de que no se liquidó. |
| CholoNet | `transfer_id`, participantes, moneda, importe y huella de la instrucción | Persistir estados y un único journal central por transferencia; despachar comandos durables usando la misma identidad. |
| Banco receptor | Identidades de transferencia, entrega, participante y cuenta receptora | Aplicar inbox y abono en una transacción local; duplicados idénticos devuelven el mismo resultado. |

Las identidades de cuenta siempre se interpretan junto con el participante propietario. Un identificador recibido desde otro banco nunca se busca ni se acredita como cuenta local del pagador.

## Secuencia y recuperación

1. Autenticar al cliente y comprobar su titularidad. Crear o recuperar una identidad durable de pago; igual clave con distinta huella produce conflicto antes de modificar el QR o el saldo.
2. Validar el QR en el banco que lo emitió. Un QR dinámico se vincula a la misma identidad durable; una verificación independiente no lo consume. Cada comunicación entre servicios exige autenticación y autorización para su participante.
3. Reservar en el banco pagador dentro de una transacción local. La repetición idéntica conserva la misma reserva; la aceptación no representa una liquidación.
4. Persistir y avanzar la instrucción en CholoNet hasta `READY_FOR_SETTLEMENT`. El journal central único establece `SETTLED`. Reintentos usan `transfer_id` e idempotencia originales.
5. Tras evidencia de liquidación, solicitar la captura de la reserva. La entrega al receptor espera evidencia durable de captura; `COMPLETED` exige evidencia tanto de captura como de abono receptor. Una captura incierta mantiene el estado pendiente o `UNKNOWN_PENDING_RECONCILIATION` y conserva la reserva; se reintenta el mismo comando o se escala a revisión manual.
6. Reconciliar reserva, liquidación, captura y entrega con evidencia de sus propietarios. Un timeout o resultado contradictorio permanece pendiente o `UNKNOWN_PENDING_RECONCILIATION`; nunca se libera una reserva ni se crea una transferencia nueva suponiendo que el paso remoto falló.

Para el mismo banco, usar una transferencia local idempotente y una transacción local para el QR y el journal; no emitir un evento interbancario ficticio. La interfaz debe mostrar el estado que exista realmente, sin inferir `COMPLETED` desde un `202`.

## Contratos de identidad y estados

- El banco pagador es autoridad de la reserva; CholoNet mantiene una proyección y evidencia, no modifica tablas bancarias. Los comandos de reserva, captura, liberación, liquidación y abono tienen identidades de operación separadas, durables y ligadas al mismo `transfer_id`. Cada operación compara una huella inmutable de participante, cuenta, importe, moneda y QR cuando corresponda; una repetición con otra huella se rechaza sin efectos.
- La reserva bancaria transiciona atómicamente de `ACTIVE` a `CAPTURED` o `RELEASED`, nunca a ambos. Cada comando registra identidad, huella y resultado durable; el control concurrente bloquea la cuenta y evita sobrerreservar. La captura bloquea en orden la cuenta pagadora y una cuenta de compensación interbancaria **local del pagador**, configurada explícitamente; reduce la reserva, debita al cliente, acredita esa cuenta y registra un journal equilibrado en una sola transacción. No utiliza la cuenta de compensación del receptor. La liberación posterior a una liquidación confirmada queda prohibida: una corrección posterior usa una operación compensatoria explícita, no reescribe journals.
- Para QR dinámico, el banco propietario mantiene un único vínculo durable de `UNCONSUMED` a una operación `CLAIMED` y luego `CONSUMED`; una solicitud concurrente de otra identidad no puede obtener autorización simultánea. El tratamiento de una reclamación sin reserva exige evidencia durable y reconciliación, no vencimiento ciego. El QR estático es reutilizable; la idempotencia corresponde a cada pago, no al payload estático.
- La evidencia de cada propietario debe identificar transferencia, participante, cuenta, importe, moneda, QR/huella, operación, reserva y journal cuando existan. CholoNet debe exponer al banco pagador evidencia autenticada procedente del journal central efectivamente confirmado y vinculada a los datos económicos de la instrucción; una firma o respuesta HTTP por sí sola no demuestra el commit. La liberación requiere evidencia durable autenticada de rechazo o expiración anterior a liquidación, con identidad y versión que impidan una liquidación concurrente; sin esa evidencia se conserva la reserva. Ninguna de esas interfaces de evidencia existe aún.
- La reconciliación es append-only y de lectura: detecta, entre otros, liquidación sin captura, captura sin liquidación, liberación posterior a liquidación, abono sin captura, QR reclamado sin reserva y divergencias de identidad. Reintenta solo la operación original o deriva a revisión manual; no altera el historial silenciosamente.
- Autorizar por separado: cliente a cuenta propia; emisor del QR a su clave y cuenta; adaptador autenticado a participante y operación permitidos; receptor únicamente a cuenta local. Una firma válida por sí sola no acredita que el llamador pueda operar sobre cualquier participante o cuenta.

## Evidencia mínima para captura y liberación

La red es dueña del resultado de liquidación. Su interfaz interna debe autenticar al banco pagador y comprobar que el `source_participant_id` solicitado coincide con el participante autorizado; no basta con acceder a la red Docker ni con aceptar una firma compartida sin asignación de identidad. Debe devolver una evidencia persistida con `transfer_id`, identidad y versión de instrucción, fuente y destino, importe, moneda, huella de la instrucción y, para liquidación, identidad del journal central confirmado y fecha de commit. El banco pagador compara todos esos campos con su reserva antes de capturar; datos faltantes, contradictorios o no disponibles dejan la operación pendiente.

El esquema actual no conserva la cuenta de origen del cliente en la instrucción central y la fecha `created_at` del journal no es, por sí sola, una fecha de commit. Antes de habilitar captura es necesario cerrar esas brechas de identidad y definir cómo se verifica la correspondencia entre la huella de instrucción y la del journal; no se debe presentar una consulta parcial como prueba suficiente de captura. Para el protocolo nuevo, el vínculo de cuenta origen y la huella de pago se transportan en un mensaje versionado, se atan de forma inmutable a la instrucción y al journal y se comprueban contra la reserva bancaria. Los mensajes y hashes legacy se conservan sin cambios; ausencia de vínculo nuevo no autoriza captura de QR interbancario.

El rechazo o expiración autoriza liberación solo cuando la red confirma durablemente un estado terminal anterior a liquidación, ligado a la misma identidad y huella. Su transición debe serializarse con la liquidación sobre la misma instrucción: después de emitir evidencia terminal, la liquidación de esa instrucción debe ser imposible. Una lectura de ausencia de journal, un timeout o una simple respuesta sin evidencia no autorizan liberar. La persistencia y verificación de estas evidencias todavía deben implementarse y probarse.

### Vinculación versionada del origen

El nuevo mensaje de reserva debe llevar `protocol_version`, `transfer_id`, `source_participant_id`, `source_account_id` y una huella de pago calculada por el banco propietario a partir de la identidad inmutable de la operación y sus campos económicos. La red debe conservar esos valores como vínculo inmutable de la instrucción y copiar el vínculo al journal en la misma transacción de liquidación. Una instrucción sin vínculo es legacy y no se convierte en evidencia de captura del protocolo QR. La red no puede acreditar la titularidad de una cuenta únicamente por el UUID comunicado: la solicitud debe autenticarse como el participante origen y la reserva debe haber sido creada por su banco bajo autorización customer-scoped.

El claim se registra de forma separada en `POST /internal/v1/qr-instructions`; no crea una instrucción. `POST /internal/v1/qr-instruction-links` es la operación versionada autenticada por el bearer del participante origen: valida el claim existente y crea `transfer_instruction` y `qr_instruction_link` inmutables dentro de una única transacción. El replay idéntico devuelve el resultado persistido; un conflicto o carrera no altera instrucción, vínculo, journal ni saldos. La operación no reserva, captura, libera, liquida ni habilita delivery por sí misma. La liquidación central puede ocurrir antes de captura, pero cualquier `qr_instruction_link` sin evidencia durable de captura queda excluido de la creación y despacho de delivery; los journals históricos legacy pueden reintentarse por su identidad existente sin habilitar un nuevo settlement claim-only. El endpoint legacy de creación de instrucciones continúa rechazando explícitamente `protocol_version`, `source_account_id` y `payment_fingerprint` en lugar de ignorarlos y crear una instrucción incompleta; hashes y envelopes legacy permanecen sin cambios.

Un replay idéntico debe conservar las mismas identidades y no crear una segunda reserva, journal ni entrega. Un replay con cualquier campo vinculado distinto debe fallar antes de causar efectos financieros. El vínculo nuevo debe coexistir con hashes y envelopes legacy byte a byte, sin recalcular ni rellenar datos históricos supuestos. La evidencia consultable debe enlazar ambas huellas cuando tengan dominios distintos, no compararlas como si fueran intercambiables.

## Invariantes de implementación

- La misma identidad y huella devuelven el resultado persistido incluso si después vence el QR o cambia el estado de la clave. Una huella distinta no consume otro QR ni altera saldo o contadores.
- Una reserva no puede capturarse y liberarse simultáneamente. Una captura repetida no crea otro débito; una entrega repetida no crea otro abono.
- Antes de liberar, debe existir evidencia durable de rechazo o expiración anterior a la liquidación. Una respuesta perdida no es evidencia de rechazo.
- No confiar en payloads QR sintéticos no firmados como prueba de propiedad: consultar al banco propietario y vincular exactamente los campos aceptados al pago.
- El estado público no puede prometer liquidación mientras existan pasos pendientes o inciertos. El historial y la reconciliación deben distinguir lo observado de lo inferido.

## Evidencia necesaria antes del merge

- Pruebas Docker con bancos y bases realmente separados, QR estático y dinámico, pago local e interbancario.
- Replay idéntico después de expiración, conflicto de payload con la misma clave y ausencia de segundo consumo/debito/abono.
- Caídas y respuestas perdidas alrededor de reserva, liquidación, captura y entrega; recuperación con la identidad original.
- Autorización de cliente y de adaptadores, aislamiento por participante y rechazo de acceso interno por proxies.
- Reconciliación de evidencia faltante o contradictoria sin modificar journals históricos silenciosamente.

El diseño no habilita por sí mismo un endpoint ni prueba que el protocolo esté implementado; cada unidad requiere sus propias pruebas y revisión.
