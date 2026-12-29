package settlement

import (
	"context"
	"testing"

	"github.com/cholopay/network/internal/instruction"
	"github.com/google/uuid"
)

func TestSettlementCannotBypassPersistedQRTerminalDecision(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	ctx := context.Background()
	source, destination, transferID, sourceAccount, destinationAccount, clearingAccount, correlation := uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New()
	if err := store.CreateAccount(ctx, source, 500); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, destination, 0); err != nil {
		t.Fatal(err)
	}
	requestHash := instruction.RequestHashWithAccounts(source, &destination, &destinationAccount, &clearingAccount, 200, "USD")
	if _, err := db.ExecContext(ctx, `INSERT INTO transfer_instruction (transfer_id,idempotency_key,request_hash,source_participant_id,destination_participant_id,destination_account_id,clearing_account_id,amount_minor,currency,state,schema_version,correlation_id) VALUES ($1,$2,$3,$4,$5,$6,$7,200,'USD','FUNDS_RESERVED',1,$8)`, transferID, "terminal-settlement-"+transferID.String(), requestHash, source, destination, destinationAccount, clearingAccount, correlation); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, `INSERT INTO qr_terminal_evidence (transfer_id,protocol_version,source_participant_id,source_account_id,payment_fingerprint,claim_digest,instruction_request_hash,decision,decision_id,authorization_reference) VALUES ($1,'p22-qr-v1',$2,$3,repeat('a',64),repeat('b',64),$4,'REJECTED',$5,'bank-record')`, transferID, source, sourceAccount, requestHash, uuid.New()); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, `UPDATE transfer_instruction SET state='REJECTED' WHERE transfer_id=$1`, transferID); err != nil {
		t.Fatal(err)
	}
	if _, err := store.Settle(ctx, transferID, source, destination, 200, "terminal-settlement-key", correlation, destinationAccount, clearingAccount); err != ErrQRInstructionTerminal {
		t.Fatalf("settlement after terminal decision: got %v", err)
	}
	var journals int
	if err := db.QueryRowContext(ctx, `SELECT count(*) FROM settlement_journal WHERE transfer_id=$1`, transferID).Scan(&journals); err != nil {
		t.Fatal(err)
	}
	if journals != 0 {
		t.Fatalf("terminal settlement created %d journal(s)", journals)
	}
}
