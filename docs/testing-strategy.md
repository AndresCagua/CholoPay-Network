# Estrategia de pruebas

## Checks de la fase 0

- Los archivos Markdown y Mermaid existen y están referenciados por README.
- Los documentos OpenAPI se pueden analizar como YAML y contienen convenciones de versión, seguridad, errores, idempotencia y salud.
- La configuración Compose se genera correctamente sin iniciar servicios.
- La pila Compose predeterminada no publica puertos del host, evitando colisiones.
- La prueba smoke verifica la disponibilidad de PostgreSQL y el aislamiento de las bases desde Docker.

## Checks financieros posteriores

Las pruebas unitarias y de integración deben usar datos sintéticos y APIs públicas. Prueba cada transición de estado nombrada, reservas concurrentes sobre una cuenta, claves de idempotencia duplicadas, reintentos después de una liquidación incierta, reinicio del outbox, caída del receptor y conciliación. Una prueba falla si se viola una invariante, incluso con throughput alto.

## Contrato de aceptación y evidencia

Cada criterio normativo debe especificar precondiciones y datos sintéticos, la acción o fallo inyectado, el resultado observable esperado, el comportamiento de rechazo/recuperación y el tipo de evidencia. Para una operación financiera, comprobar además el estado anterior/posterior, efectos permitidos, efectos que no deben ocurrir (saldo, reserva, journal, outbox/inbox) y la consulta autorizada usada para observarlos. Una respuesta HTTP exitosa por sí sola no prueba un efecto financiero.

La evidencia de aceptación debe permitir rastrear requisito, ruta/versionado de contrato, commit evaluado, comando/runner y código de salida, entorno/imágenes relevantes, parámetros y semilla, identificador de ejecución si existe, resultado y límites. Un marcador PASS o un merge resumidos en una tarea se conservan como evidencia registrada, pero no se describen como ejecución reproducida si no está disponible su salida o contexto. Especificación, código, merge, aceptación y aprobación humana de alcance se registran por separado.

Las necesidades de operación, recuperación, observabilidad, seguridad, auditoría y rendimiento son requisitos de diseño y deben tener pruebas observables dentro del alcance aprobado. Los valores numéricos de disponibilidad, RPO/RTO, latencia, throughput/capacidad y retención requieren aprobación explícita; mientras no exista, registrar la decisión y no inventar umbrales ni convertir mediciones sintéticas en garantías.

## Evidencia de Docker exclusivo

Las compilaciones, pruebas, migraciones, bases de datos y procesos de servicio se ejecutan dentro de contenedores Compose. El prerrequisito del host es Docker Engine y el complemento Compose. Registra comando, código de salida, etiquetas de imagen, logs de contenedores, parámetros, semilla, commit y limitaciones. Una línea base descriptiva no equivale a un SLO: su valor y perfil objetivo deben aprobarse antes de usarlos como umbral de aceptación.
