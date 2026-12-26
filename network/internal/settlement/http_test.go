package settlement

import (
	"bytes"
	"context"
	"encoding/json"
	"github.com/google/uuid"
	_ "github.com/jackc/pgx/v5/stdlib"
	"io"
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestReplayHTTPRequiresOperatorBearer(t *testing.T) {
	t.Setenv("OPERATOR_CONSOLE_TOKEN", "operator-test-token")
	mux := http.NewServeMux()
	NewHandler(nil).Register(mux)
	for _, authorization := range []string{"", "wrong-token", "operator-test-token", "Basic operator-test-token", "Bearer wrong-token"} {
		req := httptest.NewRequest(http.MethodPost, "/internal/v1/settlement-deliveries/00000000-0000-4000-8000-000000000001/replay", nil)
		if authorization != "" {
			req.Header.Set("Authorization", authorization)
		}
		response := httptest.NewRecorder()
		mux.ServeHTTP(response, req)
		if response.Code != http.StatusUnauthorized {
			t.Fatalf("Authorization %q: se esperaba 401, se obtuvo %d", authorization, response.Code)
		}
	}
}

func TestReplayHTTPRejectsMissingOperatorTokenConfiguration(t *testing.T) {
	t.Setenv("OPERATOR_CONSOLE_TOKEN", "")
	mux := http.NewServeMux()
	NewHandler(nil).Register(mux)
	req := httptest.NewRequest(http.MethodPost, "/internal/v1/settlement-deliveries/00000000-0000-4000-8000-000000000001/replay", nil)
	req.Header.Set("Authorization", "Bearer operator-test-token")
	response := httptest.NewRecorder()
	mux.ServeHTTP(response, req)
	if response.Code != http.StatusUnauthorized {
		t.Fatalf("sin token configurado: se esperaba 401, se obtuvo %d", response.Code)
	}
}

func TestQRSettlementEvidenceIsParticipantScopedAndJournalBacked(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	source, destination := uuid.New(), uuid.New()
	destinationAccount, clearingAccount, transferID, correlationID, sourceAccount := uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New()
	if err := store.CreateAccount(context.Background(), source, 500); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(context.Background(), destination, 0); err != nil {
		t.Fatal(err)
	}
	readyInstruction(t, db, transferID, source, destination, 200, correlationID, destinationAccount, clearingAccount)
	payload, _ := json.Marshal(map[string]any{"protocol_version": "p22-qr-v1", "transfer_id": transferID, "idempotency_key": "qr-evidence-key", "source_participant_id": source, "destination_participant_id": destination, "source_account_id": sourceAccount, "destination_account_id": destinationAccount, "clearing_account_id": clearingAccount, "amount_minor": 200, "currency": "USD", "payment_fingerprint": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "correlation_id": correlationID})
	if _, err := db.Exec(`INSERT INTO qr_source_binding (transfer_id,idempotency_key,source_participant_id,source_account_id,request_digest,request_payload) VALUES ($1,$2,$3,$4,$5,$6::jsonb)`, transferID, "qr-evidence-key", source, sourceAccount, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", string(payload)); err != nil {
		t.Fatal(err)
	}
	journal, err := store.Settle(context.Background(), transferID, source, destination, 200, "qr-evidence-key", correlationID, destinationAccount, clearingAccount)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := db.Exec(`UPDATE settlement_journal SET qr_source_account_id=NULL,qr_payment_fingerprint=NULL WHERE transfer_id=$1`, transferID); err != nil {
		t.Fatal(err)
	}
	if _, err := db.Exec(`UPDATE qr_source_binding SET request_payload=jsonb_set(request_payload,'{transfer_id}',to_jsonb($2::text)) WHERE transfer_id=$1`, transferID, uuid.New()); err != nil {
		t.Fatal(err)
	}
	if err := Migrate(context.Background(), db); err != nil {
		t.Fatalf("reject mismatched historical QR identity: %v", err)
	}
	var backfilled bool
	if err := db.QueryRow(`SELECT qr_source_account_id IS NOT NULL OR qr_payment_fingerprint IS NOT NULL FROM settlement_journal WHERE transfer_id=$1`, transferID).Scan(&backfilled); err != nil {
		t.Fatal(err)
	}
	if backfilled {
		t.Fatal("migration copied values from a claim with mismatched payload transfer_id")
	}
	if _, err := db.Exec(`UPDATE qr_source_binding SET request_payload=$2::jsonb WHERE transfer_id=$1`, transferID, string(payload)); err != nil {
		t.Fatal(err)
	}
	if _, err := db.Exec(`UPDATE qr_source_binding SET request_payload=jsonb_set(request_payload,'{source_participant_id}',to_jsonb($2::text)) WHERE transfer_id=$1`, transferID, uuid.New()); err != nil {
		t.Fatal(err)
	}
	if err := Migrate(context.Background(), db); err != nil {
		t.Fatalf("reject mismatched historical QR source participant: %v", err)
	}
	if err := db.QueryRow(`SELECT qr_source_account_id IS NOT NULL OR qr_payment_fingerprint IS NOT NULL FROM settlement_journal WHERE transfer_id=$1`, transferID).Scan(&backfilled); err != nil {
		t.Fatal(err)
	}
	if backfilled {
		t.Fatal("migration copied values from a claim with mismatched payload source_participant_id")
	}
	if _, err := db.Exec(`UPDATE qr_source_binding SET request_payload=$2::jsonb WHERE transfer_id=$1`, transferID, string(payload)); err != nil {
		t.Fatal(err)
	}
	if err := Migrate(context.Background(), db); err != nil {
		t.Fatalf("backfill matching legacy QR journal: %v", err)
	}
	replayed, err := store.Settle(context.Background(), transferID, source, destination, 200, "different-settlement-key", correlationID, destinationAccount, clearingAccount)
	if err != nil {
		t.Fatalf("QR transfer retry should resolve by stable transfer ID: %v", err)
	}
	if replayed.JournalID != journal.JournalID {
		t.Fatalf("QR retry returned journal %s, want %s", replayed.JournalID, journal.JournalID)
	}
	mux := http.NewServeMux()
	NewHandler(store).Register(mux)
	t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", `{"`+source.String()+`":"synthetic-source-token","`+destination.String()+`":"synthetic-destination-token"}`)
	for _, token := range []string{"", "unrecognized-participant-token"} {
		req := httptest.NewRequest(http.MethodGet, "/internal/v1/settlements/"+transferID.String()+"/evidence", nil)
		if token != "" {
			req.Header.Set("Authorization", "Bearer "+token)
		}
		response := httptest.NewRecorder()
		mux.ServeHTTP(response, req)
		if response.Code != http.StatusUnauthorized {
			t.Fatalf("invalid participant token: expected 401, got %d", response.Code)
		}
	}
	wrongParticipant := httptest.NewRequest(http.MethodGet, "/internal/v1/settlements/"+transferID.String()+"/evidence", nil)
	wrongParticipant.Header.Set("Authorization", "Bearer synthetic-destination-token")
	wrongResponse := httptest.NewRecorder()
	mux.ServeHTTP(wrongResponse, wrongParticipant)
	if wrongResponse.Code != http.StatusNotFound {
		t.Fatalf("valid token for other participant should not discover evidence, got %d", wrongResponse.Code)
	}
	req := httptest.NewRequest(http.MethodGet, "/internal/v1/settlements/"+transferID.String()+"/evidence", nil)
	req.Header.Set("Authorization", "Bearer synthetic-source-token")
	response := httptest.NewRecorder()
	mux.ServeHTTP(response, req)
	if response.Code != http.StatusOK {
		t.Fatalf("matching journal evidence: expected 200, got %d: %s", response.Code, response.Body.String())
	}
	var evidence qrSettlementEvidence
	if err := json.NewDecoder(response.Body).Decode(&evidence); err != nil {
		t.Fatal(err)
	}
	if evidence.JournalID == "" || evidence.State != "SETTLED_JOURNAL_COMMITTED" || evidence.SourceAccountID != sourceAccount.String() || evidence.PaymentFingerprint != "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa" || evidence.PayerCapture != "NOT_PROVEN" {
		t.Fatalf("unexpected evidence: %+v", evidence)
	}
}

func TestSettlementRejectsQRClaimEconomicMismatchWithoutJournal(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	source, destination, transferID, sourceAccount, destinationAccount, clearingAccount, correlationID := uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New()
	if err := store.CreateAccount(context.Background(), source, 500); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(context.Background(), destination, 0); err != nil {
		t.Fatal(err)
	}
	readyInstruction(t, db, transferID, source, destination, 200, correlationID, destinationAccount, clearingAccount)
	payload, _ := json.Marshal(map[string]any{"protocol_version": "p22-qr-v1", "transfer_id": transferID, "idempotency_key": "qr-mismatch-key", "source_participant_id": source, "destination_participant_id": destination, "source_account_id": sourceAccount, "destination_account_id": destinationAccount, "clearing_account_id": clearingAccount, "amount_minor": 200, "currency": "USD", "payment_fingerprint": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "correlation_id": correlationID})
	if _, err := db.Exec(`INSERT INTO qr_source_binding (transfer_id,idempotency_key,source_participant_id,source_account_id,request_digest,request_payload) VALUES ($1,$2,$3,$4,$5,$6::jsonb)`, transferID, "qr-mismatch-key", source, sourceAccount, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", string(payload)); err != nil {
		t.Fatal(err)
	}
	if _, err := store.Settle(context.Background(), transferID, source, destination, 199, "qr-mismatch-key", correlationID, destinationAccount, clearingAccount); err == nil {
		t.Fatal("expected source claim mismatch to reject settlement")
	}
	var journals int
	if err := db.QueryRow(`SELECT count(*) FROM settlement_journal WHERE transfer_id=$1`, transferID).Scan(&journals); err != nil {
		t.Fatal(err)
	}
	if journals != 0 {
		t.Fatalf("mismatched claim wrote %d journals", journals)
	}
	account, err := store.SettlementAccount(context.Background(), source)
	if err != nil {
		t.Fatal(err)
	}
	if account.BalanceMinor != 500 {
		t.Fatalf("mismatched claim changed settlement balance to %d", account.BalanceMinor)
	}
}

func TestSettlementHTTPRequiresSourceParticipantBearerBeforeMutation(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	source, destination := uuid.New(), uuid.New()
	destinationAccount, clearingAccount, transferID, correlationID := uuid.New(), uuid.New(), uuid.New(), uuid.New()
	if err := store.CreateAccount(context.Background(), source, 500); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(context.Background(), destination, 0); err != nil {
		t.Fatal(err)
	}
	readyInstruction(t, db, transferID, source, destination, 200, correlationID, destinationAccount, clearingAccount)
	t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", `{"`+source.String()+`":"synthetic-source-token","`+destination.String()+`":"synthetic-destination-token"}`)
	mux := http.NewServeMux()
	NewHandler(store).Register(mux)
	payload, err := json.Marshal(map[string]any{"transfer_id": transferID, "source_participant_id": source, "destination_participant_id": destination, "amount_minor": 200, "idempotency_key": "http-auth-settlement-key", "correlation_id": correlationID, "destination_account_id": destinationAccount, "clearing_account_id": clearingAccount})
	if err != nil {
		t.Fatal(err)
	}
	for _, authorization := range []string{"", "Bearer synthetic-destination-token", "Bearer unknown-participant-token"} {
		req := httptest.NewRequest(http.MethodPost, "/internal/v1/settlements", bytes.NewReader(payload))
		if authorization != "" {
			req.Header.Set("Authorization", authorization)
		}
		response := httptest.NewRecorder()
		mux.ServeHTTP(response, req)
		if response.Code != http.StatusUnauthorized || response.Body.String() != "autenticación requerida\n" {
			t.Fatalf("Authorization %q: expected exact 401 authentication rejection, got %d %q", authorization, response.Code, response.Body.String())
		}
		var journals int
		if err := db.QueryRow(`SELECT count(*) FROM settlement_journal WHERE transfer_id=$1`, transferID).Scan(&journals); err != nil {
			t.Fatal(err)
		}
		account, err := store.SettlementAccount(context.Background(), source)
		if err != nil {
			t.Fatal(err)
		}
		if journals != 0 || account.BalanceMinor != 500 {
			t.Fatalf("rejected request changed state: journals=%d source_balance=%d", journals, account.BalanceMinor)
		}
	}
	req := httptest.NewRequest(http.MethodPost, "/internal/v1/settlements", bytes.NewReader(payload))
	req.Header.Set("Authorization", "Bearer synthetic-source-token")
	response := httptest.NewRecorder()
	mux.ServeHTTP(response, req)
	if response.Code != http.StatusCreated {
		t.Fatalf("source participant token should settle: got %d %q", response.Code, response.Body.String())
	}
	var journals int
	if err := db.QueryRow(`SELECT count(*) FROM settlement_journal WHERE transfer_id=$1`, transferID).Scan(&journals); err != nil {
		t.Fatal(err)
	}
	account, err := store.SettlementAccount(context.Background(), source)
	if err != nil {
		t.Fatal(err)
	}
	if journals != 1 || account.BalanceMinor != 300 {
		t.Fatalf("authorized settlement effects: journals=%d source_balance=%d", journals, account.BalanceMinor)
	}
}

func TestSettlementHTTPReportsSettledOnlyAfterJournalCommit(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	ctx := context.Background()
	source, destination := uuid.New(), uuid.New()
	destinationAccount, clearingAccount := uuid.New(), uuid.New()
	if err := store.CreateAccount(ctx, source, 500); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, destination, 0); err != nil {
		t.Fatal(err)
	}
	// El endpoint debe consumir una instrucción ya lista para liquidación.
	transferID := uuid.New()
	correlationID := uuid.New()
	readyInstruction(t, db, transferID, source, destination, 200, correlationID, destinationAccount, clearingAccount)
	mux := http.NewServeMux()
	NewHandler(store).Register(mux)
	server := httptest.NewServer(mux)
	defer server.Close()
	t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", `{"`+source.String()+`":"synthetic-source-token"}`)
	payload, _ := json.Marshal(map[string]any{"transfer_id": transferID, "source_participant_id": source, "destination_participant_id": destination, "amount_minor": 200, "idempotency_key": "http-settlement-key", "correlation_id": correlationID, "destination_account_id": destinationAccount, "clearing_account_id": clearingAccount})
	request, err := http.NewRequest(http.MethodPost, server.URL+"/internal/v1/settlements", bytes.NewReader(payload))
	if err != nil {
		t.Fatal(err)
	}
	request.Header.Set("Authorization", "Bearer synthetic-source-token")
	response, err := http.DefaultClient.Do(request)
	if err != nil {
		t.Fatal(err)
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusCreated {
		var detail []byte
		detail, _ = io.ReadAll(response.Body)
		t.Fatalf("se esperaba 201, se obtuvo %d: %s", response.StatusCode, detail)
	}
	var body struct {
		State string `json:"state"`
	}
	if err := json.NewDecoder(response.Body).Decode(&body); err != nil {
		t.Fatal(err)
	}
	if body.State != "SETTLED" {
		t.Fatalf("estado inesperado %q", body.State)
	}
}
