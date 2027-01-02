# P25: aceptación interbancaria de pagos QR

Desde una copia Git limpia de la revisión que quieres verificar:

```sh
bash infra/tests/run_p25_qr_acceptance.sh
```

Usa un entorno Docker de pruebas: se necesitan Docker Compose v2, Bash, Git, Python 3 y acceso al registro de imágenes y a Maven Central si las dependencias no están disponibles. Las redes internas usan `10.253.224.0/24` y `10.253.225.0/24`; no ejecutes dos copias al mismo tiempo ni uses el comando si esas subredes ya están ocupadas. No se requieren tokens reales, configuración local ni acceso a servicios de producción.

El comando prepara dependencias con el POM del commit y una prueba mínima. Después ejecuta la aceptación Maven sin red externa, contra tres bancos y Network reales en redes propias, sin publicar puertos ni montar el socket Docker en los contenedores. Los reinicios se ordenan desde el host y conservan los volúmenes de la ejecución. Al salir, el comando elimina los recursos del proyecto aislado que creó.

| Escenario | Evidencia esperada |
| --- | --- |
| Solicitudes concurrentes, Costa → Sierra y Costa → Oriente | Una identidad de transferencia y un abono por destino. Cambiar importe o destino con la misma clave devuelve `409`. |
| Dos pagos de USD 7 contra USD 10 | Un solo pago capturado, `422 insufficient_funds` para el otro, saldos de USD 3, USD 7 y USD 0, y movimientos contables por el importe en USD solo en origen y destino ganador. |
| Autorización de lectura | Otro titular de Costa no puede consultar la reserva. Oriente no puede consultar la evidencia de un pago Costa → Sierra. El titular y el participante autorizados sí pueden consultarlas. |
| Reinicio antes de la confirmación central | Reserva activa y saldo contable intacto durante el reinicio, sin abono ni evidencia de liquidación. Tras reanudar, el pago se captura una vez. |
| Reinicio después de la confirmación central con respuesta perdida | Misma identidad y evidencia central al reintentar. Un solo débito y un solo abono. |
| Conciliación de las dos transferencias reiniciadas | Cada ejecución se vuelve a consultar por su identificador y devuelve cero diferencias. |

La salida satisfactoria incluye cinco pruebas Maven sin fallos ni omisiones, dos cambios comprobados de marcas de arranque y dos líneas de conciliación persistida. No equivale a una prueba con dinero real ni certifica operación, cumplimiento regulatorio, seguridad completa o recuperación en todas las fronteras. El fallo previo a la confirmación se inyecta solo en el fixture al pausar `ready-for-settlement`; el posterior oculta el recibo original y devuelve `504` al cliente de prueba.
