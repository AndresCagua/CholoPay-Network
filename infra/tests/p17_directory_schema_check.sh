#!/bin/sh
set -eu
grep -q 'directory_key_history_participant_order' network/migrations/V10__directory_audit_export.sql
grep -q 'directory_key_history' network/internal/directory/audit.go
grep -q 'audit/export' network/internal/directory/http.go
printf '%s\n' 'P17 DIRECTORY SCHEMA PASS'
