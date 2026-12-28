package instruction

import (
	"bytes"
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"testing"

	"github.com/cholopay/network/internal/transfer"
	"github.com/google/uuid"
	_ "github.com/jackc/pgx/v5/stdlib"
)

func TestLegacyGenericTransitionToExpiredRemainsAllowed(t *testing.T) {
	db := terminalTestDB(t)
	defer db.Close()
	ctx := context.Background()
	if err := Migrate(ctx, db); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, "TRUNCATE qr_terminal_evidence, qr_instruction_link, qr_source_binding, transfer_instruction CASCADE"); err != nil {
		t.Fatal(err)
	}
	transferID, source, destination, destinationAccount, clearing, correlation := uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New()
	requestHash := RequestHashWithAccounts(source, &destination, &destinationAccount, &clearing, 100, "USD")
	if _, err := db.ExecContext(ctx, `INSERT INTO transfer_instruction (transfer_id,idempotency_key,request_hash,source_participant_id,destination_participant_id,destination_account_id,clearing_account_id,amount_minor,currency,state,schema_version,correlation_id) VALUES ($1,$2,$3,$4,$5,$6,$7,100,'USD','FUNDS_RESERVED',1,$8)`, transferID, "legacy-expired-"+transferID.String(), requestHash, source, destination, destinationAccount, clearing, correlation); err != nil {
		t.Fatal(err)
	}
	if err := NewStore(db).Advance(ctx, transferID, transfer.Expired, uuid.New()); err != nil {
		t.Fatalf("legacy expiry transition changed: %v", err)
	}
	var state transfer.State
	if err := db.QueryRowContext(ctx, "SELECT state FROM transfer_instruction WHERE transfer_id=$1", transferID).Scan(&state); err != nil {
		t.Fatal(err)
	}
	if state != transfer.Expired {
		t.Fatalf("legacy state=%s, want EXPIRED", state)
	}
}

func TestQRGenericTransitionCannotCreateTerminalStateWithoutEvidence(t *testing.T) {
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
	for _, terminal := range []transfer.State{transfer.Rejected, transfer.Expired} {
		if err := store.Advance(ctx, transferID, terminal, uuid.New()); err == nil {
			t.Fatalf("QR generic transition to %s unexpectedly succeeded", terminal)
		}
		var state transfer.State
		if err := db.QueryRowContext(ctx, "SELECT state FROM transfer_instruction WHERE transfer_id=$1", transferID).Scan(&state); err != nil {
			t.Fatal(err)
		}
		if state != transfer.FundsReserved {
			t.Fatalf("state=%s after rejected generic terminal transition", state)
		}
	}
}

func TestQRTerminalRequiresAuthenticatedBankAndRecordsImmutableDecision(t *testing.T) {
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
	t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", `{"`+source.String()+`":"terminal-source-token"}`)
	mux := http.NewServeMux()
	NewHandler(NewStore(db)).Register(mux)
	body := map[string]any{"transfer_id": transferID, "source_participant_id": source, "decision": "REJECTED", "decision_id": uuid.New(), "authorization_reference": "bank-auth-123"}
	encoded, _ := json.Marshal(body)
	unauth := httptest.NewRequest(http.MethodPost, "/internal/v1/qr-instruction-terminals", bytes.NewReader(encoded))
	unauthResponse := httptest.NewRecorder()
	mux.ServeHTTP(unauthResponse, unauth)
	if unauthResponse.Code != http.StatusUnauthorized {
		t.Fatalf("unauthenticated terminal request: got %d", unauthResponse.Code)
	}
	request := httptest.NewRequest(http.MethodPost, "/internal/v1/qr-instruction-terminals", bytes.NewReader(encoded))
	request.Header.Set("Authorization", "Bearer terminal-source-token")
	response := httptest.NewRecorder()
	mux.ServeHTTP(response, request)
	if response.Code != http.StatusAccepted {
		t.Fatalf("terminal request: got %d: %s", response.Code, response.Body.String())
	}
	var state string
	if err := db.QueryRowContext(ctx, "SELECT state FROM transfer_instruction WHERE transfer_id=$1", transferID).Scan(&state); err != nil {
		t.Fatal(err)
	}
	if state != "REJECTED" {
		t.Fatalf("state=%s, want REJECTED", state)
	}
	var storedDecision, storedAuth, storedAccount, storedFingerprint string
	if err := db.QueryRowContext(ctx, `SELECT decision,authorization_reference,source_account_id::text,payment_fingerprint FROM qr_terminal_evidence WHERE transfer_id=$1`, transferID).Scan(&storedDecision, &storedAuth, &storedAccount, &storedFingerprint); err != nil {
		t.Fatal(err)
	}
	if storedDecision != "REJECTED" || storedAuth != "bank-auth-123" || storedAccount != sourceAccount.String() || storedFingerprint != "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" {
		t.Fatalf("unexpected terminal evidence: %s %s %s %s", storedDecision, storedAuth, storedAccount, storedFingerprint)
	}
	if err := NewStore(db).Advance(ctx, transferID, "READY_FOR_SETTLEMENT", uuid.New()); err == nil {
		t.Fatal("generic transition bypassed terminal finality")
	}
	replay := httptest.NewRequest(http.MethodPost, "/internal/v1/qr-instruction-terminals", bytes.NewReader(encoded))
	replay.Header.Set("Authorization", "Bearer terminal-source-token")
	replayResponse := httptest.NewRecorder()
	mux.ServeHTTP(replayResponse, replay)
	if replayResponse.Code != http.StatusOK {
		t.Fatalf("identical terminal replay: got %d", replayResponse.Code)
	}
	body["authorization_reference"] = "different-bank-record"
	conflictBody, _ := json.Marshal(body)
	conflict := httptest.NewRequest(http.MethodPost, "/internal/v1/qr-instruction-terminals", bytes.NewReader(conflictBody))
	conflict.Header.Set("Authorization", "Bearer terminal-source-token")
	conflictResponse := httptest.NewRecorder()
	mux.ServeHTTP(conflictResponse, conflict)
	if conflictResponse.Code != http.StatusConflict {
		t.Fatalf("conflicting terminal replay: got %d", conflictResponse.Code)
	}
	var count int
	if err := db.QueryRowContext(ctx, "SELECT count(*) FROM qr_terminal_evidence WHERE transfer_id=$1", transferID).Scan(&count); err != nil {
		t.Fatal(err)
	}
	if count != 1 {
		t.Fatalf("terminal evidence count=%d, want 1", count)
	}
	if _, err := db.ExecContext(ctx, "UPDATE qr_terminal_evidence SET authorization_reference='mutated' WHERE transfer_id=$1", transferID); err == nil {
		t.Fatal("terminal evidence was mutable")
	}
}

func TestQRTerminalRejectsParticipantSuppliedExpiry(t *testing.T) {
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
	t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", `{"`+source.String()+`":"terminal-source-token"}`)
	mux := http.NewServeMux()
	NewHandler(NewStore(db)).Register(mux)
	body, _ := json.Marshal(map[string]any{"transfer_id": transferID, "source_participant_id": source, "decision": "EXPIRED", "decision_id": uuid.New(), "authorization_reference": "bank-auth-456"})
	req := httptest.NewRequest(http.MethodPost, "/internal/v1/qr-instruction-terminals", bytes.NewReader(body))
	req.Header.Set("Authorization", "Bearer terminal-source-token")
	resp := httptest.NewRecorder()
	mux.ServeHTTP(resp, req)
	if resp.Code != http.StatusBadRequest {
		t.Fatalf("participant-supplied expiry must be disabled: got %d", resp.Code)
	}
	var count int
	if err := db.QueryRowContext(ctx, "SELECT count(*) FROM qr_terminal_evidence WHERE transfer_id=$1", transferID).Scan(&count); err != nil {
		t.Fatal(err)
	}
	if count != 0 {
		t.Fatalf("late terminal decision persisted evidence: %d", count)
	}
}

func terminalTestDB(t *testing.T) *sql.DB {
	t.Helper()
	url := os.Getenv("NETWORK_DB_URL")
	if url == "" {
		t.Skip("NETWORK_DB_URL es necesario para la prueba de integración de Docker")
	}
	db, err := sql.Open("pgx", url)
	if err != nil {
		t.Fatal(err)
	}
	if err := db.Ping(); err != nil {
		db.Close()
		t.Fatal(err)
	}
	return db
}

func insertTerminalFixture(t *testing.T, db *sql.DB, transferID, source, destination, sourceAccount, destinationAccount, clearing, correlation uuid.UUID) {
	t.Helper()
	requestHash := RequestHashWithAccounts(source, &destination, &destinationAccount, &clearing, 100, "USD")
	if _, err := db.Exec(`INSERT INTO transfer_instruction (transfer_id,idempotency_key,request_hash,source_participant_id,destination_participant_id,destination_account_id,clearing_account_id,amount_minor,currency,state,schema_version,correlation_id) VALUES ($1,$2,$3,$4,$5,$6,$7,100,'USD','FUNDS_RESERVED',1,$8)`, transferID, "terminal-"+transferID.String(), requestHash, source, destination, destinationAccount, clearing, correlation); err != nil {
		t.Fatal(err)
	}
	payload := `{"protocol_version":"p22-qr-v1","transfer_id":"` + transferID.String() + `","idempotency_key":"terminal-` + transferID.String() + `","source_participant_id":"` + source.String() + `","destination_participant_id":"` + destination.String() + `","source_account_id":"` + sourceAccount.String() + `","destination_account_id":"` + destinationAccount.String() + `","clearing_account_id":"` + clearing.String() + `","amount_minor":100,"currency":"USD","payment_fingerprint":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","correlation_id":"` + correlation.String() + `"}`
	digest := sha256.Sum256([]byte(payload))
	claimDigest := hex.EncodeToString(digest[:])
	if _, err := db.Exec(`INSERT INTO qr_source_binding (transfer_id,idempotency_key,source_participant_id,source_account_id,request_digest,request_payload) VALUES ($1,$2,$3,$4,$5,$6::jsonb)`, transferID, "terminal-"+transferID.String(), source, sourceAccount, claimDigest, payload); err != nil {
		t.Fatal(err)
	}
	if _, err := db.Exec(`INSERT INTO qr_instruction_link (transfer_id,protocol_version,source_participant_id,source_account_id,payment_fingerprint,claim_digest) VALUES ($1,'p22-qr-v1',$2,$3,repeat('a',64),$4)`, transferID, source, sourceAccount, claimDigest); err != nil {
		t.Fatal(err)
	}
}
