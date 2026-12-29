package settlement

import (
	"bytes"
	"context"
	"database/sql"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"

	"github.com/cholopay/network/internal/instruction"
	"github.com/cholopay/network/internal/transfer"
	"github.com/google/uuid"
)

func TestConcurrentQRTerminalAndSettlementSerialize(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	ctx := context.Background()
	source, destination, sourceAccount, destinationAccount, clearing, transferID, correlation := uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New()
	if err := store.CreateAccount(ctx, source, 500); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, destination, 0); err != nil {
		t.Fatal(err)
	}
	insertSettlementQRFixture(t, db, transferID, source, destination, sourceAccount, destinationAccount, clearing, correlation)
	t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", `{"`+source.String()+`":"terminal-source-token"}`)
	mux := http.NewServeMux()
	instruction.NewHandler(instruction.NewStore(db)).Register(mux)
	body, _ := json.Marshal(map[string]any{"transfer_id": transferID, "source_participant_id": source, "decision": "REJECTED", "decision_id": uuid.New(), "authorization_reference": "bank-record-settlement-race"})
	start := make(chan struct{})
	var terminalStatus int
	var settlementErr error
	var wg sync.WaitGroup
	wg.Add(2)
	go func() {
		defer wg.Done()
		<-start
		req := httptest.NewRequest(http.MethodPost, "/internal/v1/qr-instruction-terminals", bytes.NewReader(body))
		req.Header.Set("Authorization", "Bearer terminal-source-token")
		response := httptest.NewRecorder()
		mux.ServeHTTP(response, req)
		terminalStatus = response.Code
	}()
	go func() {
		defer wg.Done()
		<-start
		istore := instruction.NewStore(db)
		if err := istore.Advance(ctx, transferID, transfer.ReadyForSettlement, uuid.New()); err != nil {
			settlementErr = err
			return
		}
		_, settlementErr = store.Settle(ctx, transferID, source, destination, 100, "race-"+transferID.String(), correlation, destinationAccount, clearing)
	}()
	close(start)
	wg.Wait()
	terminalWon := terminalStatus == http.StatusAccepted && settlementErr != nil
	settlementWon := terminalStatus == http.StatusConflict && settlementErr == nil
	if !terminalWon && !settlementWon {
		t.Fatalf("invalid terminal/settlement race: terminal_status=%d settlement=%v", terminalStatus, settlementErr)
	}
	var state transfer.State
	if err := db.QueryRowContext(ctx, "SELECT state FROM transfer_instruction WHERE transfer_id=$1", transferID).Scan(&state); err != nil {
		t.Fatal(err)
	}
	var journals int
	if err := db.QueryRowContext(ctx, "SELECT count(*) FROM settlement_journal WHERE transfer_id=$1", transferID).Scan(&journals); err != nil {
		t.Fatal(err)
	}
	var sourceBalance, destinationBalance int64
	if err := db.QueryRowContext(ctx, "SELECT balance_minor FROM settlement_account WHERE participant_id=$1", source).Scan(&sourceBalance); err != nil {
		t.Fatal(err)
	}
	if err := db.QueryRowContext(ctx, "SELECT balance_minor FROM settlement_account WHERE participant_id=$1", destination).Scan(&destinationBalance); err != nil {
		t.Fatal(err)
	}
	if terminalWon && (state != transfer.Rejected || journals != 0 || sourceBalance != 500 || destinationBalance != 0) {
		t.Fatalf("terminal winner effects: state=%s journals=%d balances=%d/%d", state, journals, sourceBalance, destinationBalance)
	}
	if settlementWon && (state != transfer.Settled || journals != 1 || sourceBalance != 400 || destinationBalance != 100) {
		t.Fatalf("settlement winner effects: state=%s journals=%d balances=%d/%d", state, journals, sourceBalance, destinationBalance)
	}
}

func insertSettlementQRFixture(t *testing.T, db *sql.DB, transferID, source, destination, sourceAccount, destinationAccount, clearing, correlation uuid.UUID) {
	t.Helper()
	requestHash := instruction.RequestHashWithAccounts(source, &destination, &destinationAccount, &clearing, 100, "USD")
	if _, err := db.Exec(`INSERT INTO transfer_instruction (transfer_id,idempotency_key,request_hash,source_participant_id,destination_participant_id,destination_account_id,clearing_account_id,amount_minor,currency,state,schema_version,correlation_id) VALUES ($1,$2,$3,$4,$5,$6,$7,100,'USD','FUNDS_RESERVED',1,$8)`, transferID, "race-"+transferID.String(), requestHash, source, destination, destinationAccount, clearing, correlation); err != nil {
		t.Fatal(err)
	}
	qrKeyID := uuid.New()
	payload, err := json.Marshal(struct {
		ProtocolVersion          string     `json:"protocol_version"`
		TransferID               uuid.UUID  `json:"transfer_id"`
		IdempotencyKey           string     `json:"idempotency_key"`
		SourceParticipantID      uuid.UUID  `json:"source_participant_id"`
		DestinationParticipantID uuid.UUID  `json:"destination_participant_id"`
		SourceAccountID          uuid.UUID  `json:"source_account_id"`
		DestinationAccountID     uuid.UUID  `json:"destination_account_id"`
		ClearingAccountID        uuid.UUID  `json:"clearing_account_id"`
		AmountMinor              int64      `json:"amount_minor"`
		Currency                 string     `json:"currency"`
		PaymentFingerprint       string     `json:"payment_fingerprint"`
		CorrelationID            uuid.UUID  `json:"correlation_id"`
		QRKind                   string     `json:"qr_kind"`
		QRPayloadHash            string     `json:"qr_payload_hash"`
		QRKeyID                  *uuid.UUID `json:"qr_key_id"`
	}{"p22-qr-v1", transferID, "race-" + transferID.String(), source, destination, sourceAccount, destinationAccount, clearing, 100, "USD", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", correlation, "STATIC", "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", &qrKeyID})
	if err != nil {
		t.Fatal(err)
	}
	claimDigest, err := instruction.QRBindingDigestFromJSON(payload)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := db.Exec(`INSERT INTO qr_source_binding (transfer_id,idempotency_key,source_participant_id,source_account_id,request_digest,request_payload) VALUES ($1,$2,$3,$4,$5,$6::jsonb)`, transferID, "race-"+transferID.String(), source, sourceAccount, claimDigest, string(payload)); err != nil {
		t.Fatal(err)
	}
	if _, err := db.Exec(`INSERT INTO qr_instruction_link (transfer_id,protocol_version,source_participant_id,source_account_id,payment_fingerprint,claim_digest) VALUES ($1,'p22-qr-v1',$2,$3,$4,$5)`, transferID, source, sourceAccount, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", claimDigest); err != nil {
		t.Fatal(err)
	}
}
