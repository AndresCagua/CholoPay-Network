# P19 ledger read architecture

Bank-core serves a read-only projection scoped by participant and customer token. Cursor payloads bind account and resource kind, while CSV export remains page-scoped. PostgreSQL indexes support the observed access paths.
