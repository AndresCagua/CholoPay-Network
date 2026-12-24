# ADR 0022: lectura pública del ledger

Las lecturas públicas usan proyecciones PostgreSQL indexadas, cursor por cuenta y token sintético de cliente. La exportación devuelve solo la página solicitada y comunica `X-Has-More`.

No representa dinero real, HA, exactly-once, ordering global ni tracing productivo.
