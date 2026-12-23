# P17 traceability

| Requirement | Evidence |
|---|---|
| durable audit | `network/internal/directory/audit.go` and V10 migration |
| paginated query | `GET /internal/v1/directory/audit` |
| CSV export | `GET /internal/v1/directory/audit/export` |
| fail-closed auth | `audit_test.go` and acceptance |
