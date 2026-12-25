# Contrato de aceptación P21

`infra/tests/p21_disputes_acceptance.sh` debe iniciar un proyecto Docker aislado, crear y transicionar casos HTTP, comprobar bearer, recorrer dos páginas, validar una fila de CSV, detener/restaurar PostgreSQL, reiniciar el servicio, repetir la clave original y comprobar ID/estado/eventos. Cada marcador PASS se imprime únicamente luego de la aserción correspondiente.
