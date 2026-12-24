#!/bin/sh
set -eu
grep -q 'reconciliation_run_started_order' network/migrations/V11__reconciliation_evidence_export.sql
grep -q 'ExportReconciliation' network/internal/settlement/reconcile_audit.go
grep -q 'reconciliation/export' network/internal/settlement/reconcile_http.go
printf '%s\n' 'P18 RECONCILIATION SCHEMA PASS'
