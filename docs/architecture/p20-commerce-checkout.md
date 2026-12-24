# Arquitectura P20

Commerce es un servicio Docker aislado. PostgreSQL conserva un snapshot JSONB del estado sintético; el migrador crea la tabla y el servicio expone checkout, lecturas y evidencia.
