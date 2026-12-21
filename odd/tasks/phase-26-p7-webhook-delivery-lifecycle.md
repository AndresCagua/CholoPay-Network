# Phase 26 — P7: ciclo de vida de entregas webhook

Slice funcional amplio para hacer observable y recuperable el ciclo sintético de entregas webhook, sin prometer entrega productiva ni ejecución asíncrona real.

## Specs

1. El próximo slice debe ser una funcionalidad más larga y coherente que los dos últimos PR.
2. Las issues, PR y commits de este slice deben estar en español.
3. El ciclo de webhook debe exponer estado consultable, reintentos sintéticos, mensajes muertos y recuperación explícita por interfaz pública.
4. Deben preservarse los límites Docker-only, datos sintéticos y ausencia de dinero real o garantías productivas.

## Tasks

- T1 (S1-S4): Definir contrato público de estado, reintento y recuperación de entregas; commit pendiente.
- T2 (S1-S4): Implementar rutas gateway, validación, idempotencia y límites de memoria; commit pendiente.
- T3 (S1-S4): Agregar pruebas públicas, OpenAPI, documentación y aceptación Docker; commit pendiente.

## Log

- L1. "Y compa el siguiente PR que sea una funcionalidad mas larga que al esperar las reviews nos demoramos mucho, los ultimos dos PR tranquilamente pudieron haber sido uno solo, ya sabes las issues y las PR en español asi como los commits"
- L2. La funcionalidad elegida es completar el ciclo sintético de entregas webhook con estado consultable, reintento y recuperación explícita de mensajes muertos.
- L3. La interfaz pública conserva la identidad endpoint-evento en memoria, consulta el estado sin mutarlo, permite reintentos explícitos idempotentes para entregas pendientes y recupera mensajes muertos sin duplicar el contador de intentos ni crear otra entrega.
- L4. La recuperación continúa siendo sintética y local: no realiza entregas de red, no escribe diarios, mantiene las claves y límites existentes, y devuelve errores deterministas `{error,message}` para estados inválidos o conflictos de idempotencia.
