package instruction

import (
	"context"
	"sync"
	"testing"

	"github.com/cholopay/network/internal/transfer"
	"github.com/google/uuid"
)

func TestConcurrentQRTerminalAndReadyTransitionSerialize(t *testing.T) {
	db := terminalTestDB(t)
	defer db.Close()
	ctx := context.Background()
	if err := Migrate(ctx, db); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, "TRUNCATE qr_terminal_evidence, qr_instruction_link, qr_source_binding, transfer_instruction CASCADE"); err != nil {
		t.Fatal(err)
	}
	source, destination, sourceAccount, destinationAccount, clearing, transferID, correlation := uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New()
	insertTerminalFixture(t, db, transferID, source, destination, sourceAccount, destinationAccount, clearing, correlation)
	request := qrTerminalRequest{TransferID: transferID, SourceParticipantID: source, Decision: transfer.Rejected, DecisionID: uuid.New(), AuthorizationReference: "bank-record-race"}
	start := make(chan struct{})
	var terminalErr, readyErr error
	var wg sync.WaitGroup
	wg.Add(2)
	go func() { defer wg.Done(); <-start; _, _, terminalErr = NewStore(db).RecordQRTerminal(ctx, request) }()
	go func() {
		defer wg.Done()
		<-start
		readyErr = NewStore(db).Advance(ctx, transferID, transfer.ReadyForSettlement, uuid.New())
	}()
	close(start)
	wg.Wait()
	terminalWon := terminalErr == nil && readyErr != nil
	readyWon := readyErr == nil && terminalErr != nil
	if !terminalWon && !readyWon {
		t.Fatalf("invalid race outcomes: terminal=%v ready=%v", terminalErr, readyErr)
	}
	var state transfer.State
	if err := db.QueryRowContext(ctx, "SELECT state FROM transfer_instruction WHERE transfer_id=$1", transferID).Scan(&state); err != nil {
		t.Fatal(err)
	}
	var evidence, journals int
	if err := db.QueryRowContext(ctx, "SELECT count(*) FROM qr_terminal_evidence WHERE transfer_id=$1", transferID).Scan(&evidence); err != nil {
		t.Fatal(err)
	}
	if state == transfer.Rejected && (evidence != 1 || !terminalWon) {
		t.Fatalf("terminal winner invariant failed: state=%s evidence=%d terminal=%v", state, evidence, terminalWon)
	}
	if state == transfer.ReadyForSettlement && (evidence != 0 || !readyWon) {
		t.Fatalf("ready winner invariant failed: state=%s evidence=%d ready=%v", state, evidence, readyWon)
	}
	if err := db.QueryRowContext(ctx, "SELECT count(*) FROM settlement_journal WHERE transfer_id=$1", transferID).Scan(&journals); err != nil {
		t.Fatal(err)
	}
	if journals != 0 {
		t.Fatalf("ready/terminal race created journal: %d", journals)
	}
}

func TestReadyWinnerRejectsLaterQRTerminal(t *testing.T) {
	db := terminalTestDB(t)
	defer db.Close()
	ctx := context.Background()
	if err := Migrate(ctx, db); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, "TRUNCATE qr_terminal_evidence, qr_instruction_link, qr_source_binding, transfer_instruction CASCADE"); err != nil {
		t.Fatal(err)
	}
	source, destination, sourceAccount, destinationAccount, clearing, transferID, correlation := uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New()
	insertTerminalFixture(t, db, transferID, source, destination, sourceAccount, destinationAccount, clearing, correlation)
	store := NewStore(db)
	if err := store.Advance(ctx, transferID, transfer.ReadyForSettlement, uuid.New()); err != nil {
		t.Fatal(err)
	}
	_, _, err := store.RecordQRTerminal(ctx, qrTerminalRequest{TransferID: transferID, SourceParticipantID: source, Decision: transfer.Rejected, DecisionID: uuid.New(), AuthorizationReference: "bank-record-after-ready"})
	if err != ErrQRTerminalTooLate {
		t.Fatalf("terminal after READY: got %v", err)
	}
	var evidence int
	if err := db.QueryRowContext(ctx, "SELECT count(*) FROM qr_terminal_evidence WHERE transfer_id=$1", transferID).Scan(&evidence); err != nil {
		t.Fatal(err)
	}
	if evidence != 0 {
		t.Fatalf("late terminal created evidence: %d", evidence)
	}
}
