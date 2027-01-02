# Invariantes del ledger

1. Cada journal está equilibrado: débitos más créditos suman cero por moneda.
2. Los importes son centavos enteros de USD (`BIGINT`), nunca números de punto flotante.
3. Las cuentas restringidas nunca tienen saldo disponible negativo.
4. Una instrucción de negocio no puede crear dos operaciones de liquidación.
5. Las posiciones de liquidación interbancaria conservan el valor salvo que una operación de fondeo explícita y auditada cree asientos compensatorios.
6. Los asientos publicados son inmutables; la corrección es un movimiento compensatorio.
7. Las claves de idempotencia tienen alcance, están vinculadas a un hash de solicitud y rechazan un payload diferente con HTTP 409.
8. El estado del ledger es autoritativo en PostgreSQL; las cachés y los streams de eventos pueden reconstruirse.
9. Cada operación financiera lleva identificadores de transacción, correlación, causación y auditoría.

## Criterios observables de aceptación

| Invariante / precondición | Acción | Resultado esperado | Fallo que se debe comprobar | Evidencia |
|---|---|---|---|---|
| Dos cuentas sintéticas habilitadas; importe entero positivo y misma moneda | Registrar journal de débito/crédito | La suma firmada por moneda es cero; los asientos pertenecen al mismo journal y se consultan por su identidad | Rechazo o rollback no deja journal ni altera proyecciones | Respuesta de API más consulta de journal/balance y resultado transaccional del runner |
| Cuenta restringida con saldo disponible conocido | Enviar débitos concurrentes que, en conjunto, superen el saldo | Como máximo se aceptan los cubiertos; ningún saldo disponible queda negativo | El conflicto/rechazo deja sin efecto financiero la operación no aceptada | Aserciones de saldo, reserva y journals antes/después, con IDs de intento |
| Transferencia/idempotency key válidas y payload canónico | Repetir con igual identidad y luego reutilizar clave con payload distinto | La repetición devuelve el resultado original; payload distinto se rechaza sin segundo efecto | Pérdida de respuesta/reinicio no crea un nuevo ID financiero ni altera el original | Salida HTTP, registro durable y conteo de journals/operaciones por identidad |
| Posiciones de liquidación iniciales registradas | Liquidar operaciones confirmadas y reconciliar | La suma agregada se conserva; ajuste solo mediante fondeo explícito con journal auditable | Fallo antes del commit no cambia posiciones; diferencia posterior queda registrada sin editar historial | Balances/ledgers por participante y evidencia append-only de conciliación |
| Journal publicado ya consultable | Intentar editarlo o simular fallo durante escritura | El historial publicado no cambia; una corrección autorizada agrega un asiento compensatorio | Rechazo/rollback preserva las filas preexistentes y no expone éxito aparente | Respuesta de rechazo, IDs/hash del journal antes y después y registro de auditoría |

Las pruebas usan datos sintéticos e interfaces autorizadas. Cada resultado se registra con requisito, commit, comando/runner, parámetros, entorno, salida íntegra disponible y limitaciones; no se extrapola a producción.
