#!/bin/sh
set -eu
grep -q 'public_journal_account_created_id' bank-core/src/main/resources/db/migration/V19__public_ledger_read_evidence.sql
grep -q 'X-Has-More' bank-core/src/main/java/com/cholopay/bankcore/api/PublicAccountController.java
printf '%s\n' 'P19 LEDGER SCHEMA PASS'
