# Contrato de estados de transferencias interbancarias

```mermaid
stateDiagram-v2
    [*] --> CREATED
    CREATED --> VALIDATING
    VALIDATING --> FUNDS_RESERVED: issuer reservation committed
    VALIDATING --> REJECTED: invalid request or participant
    FUNDS_RESERVED --> READY_FOR_SETTLEMENT
    FUNDS_RESERVED --> EXPIRED: deadline before settlement
    READY_FOR_SETTLEMENT --> SETTLED: central journal committed
    READY_FOR_SETTLEMENT --> UNKNOWN_PENDING_RECONCILIATION: outcome unavailable
    SETTLED --> CREDIT_PENDING: comando al receptor pendiente
    SETTLED --> UNKNOWN_PENDING_RECONCILIATION: acknowledgement incomplete
    CREDIT_PENDING --> COMPLETED: receiver inbox + credit committed
    CREDIT_PENDING --> CREDIT_PENDING: retry same transfer ID
    UNKNOWN_PENDING_RECONCILIATION --> SETTLED: journal evidence confirms commit
    UNKNOWN_PENDING_RECONCILIATION --> MANUAL_REVIEW: evidence conflicts or is missing
    SETTLED --> REFUNDED: compensating return operation
```

## Propiedad de los estados

| Estado | Autoridad | Significado |
|---|---|---|
| `CREATED`, `VALIDATING` | Network instruction store | Request accepted for validation; no financial effect |
| `FUNDS_RESERVED` | Issuer bank plus instruction store | Issuer has a durable local reservation |
| `READY_FOR_SETTLEMENT` | Network | All preconditions passed; no central journal yet |
| `SETTLED` | Network settlement ledger | One balanced central journal is committed |
| `CREDIT_PENDING` | Network and receiver inbox | Receiver credit command is durable but not applied |
| `COMPLETED` | Receiver bank and network projection | Receiver credit and issuer finalization are confirmed |
| `UNKNOWN_PENDING_RECONCILIATION` | Reconciliation subsystem | Outcome cannot safely be inferred; no new transfer may be created |
| `REFUNDED` | Derived view | A separate compensating return settled |

Cada transición contiene `schema_version`, `transfer_id`, `correlation_id`, `causation_id`, una marca de tiempo UTC y la identidad del actor/servicio. Las transiciones inválidas se rechazan sin cambiar el estado almacenado.

## Contrato observable de transición

| Precondición y acción | Resultado esperado | Casos de fallo | Evidencia requerida |
|---|---|---|---|
| Transferencia sintética creada; envío de una instrucción válida con identidad estable | Solo se avanza a `FUNDS_RESERVED` después del commit local de reserva | Participante/cuenta/importe no válidos: rechazo sin reserva ni transición de éxito | Consulta autorizada de estado, reserva e historial de transición con IDs correlacionados |
| `READY_FOR_SETTLEMENT`; orden central repetida con el mismo `transfer_id` y hash | A lo sumo un journal equilibrado; replay devuelve el resultado durable | Misma clave con hash distinto o conflicto de identidad: rechazo y sin segundo journal | Journal central, posición anterior/posterior y registro de idempotencia |
| Timeout o respuesta perdida alrededor de reserva, liquidación o abono | Mantener la misma identidad y estado incierto/pendiente; reconciliar antes de concluir | No liberar ni crear otra transferencia por ausencia de respuesta | Evidencia de cada propietario (reserva, journal central, inbox/journal receptor) y ejecución append-only de conciliación |
| `SETTLED`; entrega al receptor reintentada | `COMPLETED` solo tras evidencia de inbox y crédito durable del receptor | Cuenta/participante/evento discordante o banco caído: no completar ni duplicar el crédito | IDs de transferencia/entrega/evento, journal del receptor y proyección resultante |
| Estado terminal o transición que no figura en el grafo | Estado y evidencia existentes permanecen intactos | Rechazo observable de la transición, sin mutación financiera | Respuesta contractual, estado/historial antes y después |

La prueba documenta precondiciones, acción, estado anterior/posterior, salida ante rechazo y límites del entorno. Un HTTP 200/202, una proyección o un merge no sustituye la evidencia durable de cada propietario ni la aceptación del escenario.
