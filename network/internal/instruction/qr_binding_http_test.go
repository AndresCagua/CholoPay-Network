package instruction

import (
	"bytes"
	"context"
	"database/sql"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"testing"

	"github.com/google/uuid"
	_ "github.com/jackc/pgx/v5/stdlib"
)

func TestQRSourceBindingAuthenticatedReplayAndConflict(t *testing.T) {
	url := os.Getenv("NETWORK_DB_URL")
	if url == "" {
		t.Skip("NETWORK_DB_URL required for Docker integration")
	}
	db, err := sql.Open("pgx", url)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if err := Migrate(context.Background(), db); err != nil {
		t.Fatal(err)
	}
	source, other, destination, sourceAccount, destinationAccount, clearingAccount, transferID := uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New()
	config, _ := json.Marshal(map[string]string{source.String(): "synthetic-source-token", other.String(): "synthetic-other-token"})
	t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", string(config))
	mux := http.NewServeMux()
	NewHandler(NewStore(db)).Register(mux)
	payload := map[string]any{"protocol_version": "p22-qr-v1", "transfer_id": transferID, "idempotency_key": "qr-" + uuid.NewString(), "source_participant_id": source, "destination_participant_id": destination, "source_account_id": sourceAccount, "destination_account_id": destinationAccount, "clearing_account_id": clearingAccount, "amount_minor": 125, "currency": "USD", "payment_fingerprint": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "correlation_id": uuid.New(), "qr_kind": "DYNAMIC", "qr_payload_hash": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", "qr_payload_id": uuid.New(), "qr_key_id": uuid.New(), "qr_expires_at": "2099-01-01T00:00:00Z", "qr_reference": "regression"}
	call := func(token string) *httptest.ResponseRecorder {
		body, err := json.Marshal(payload)
		if err != nil {
			t.Fatal(err)
		}
		req := httptest.NewRequest(http.MethodPost, "/internal/v1/qr-instructions", bytes.NewReader(body))
		if token != "" {
			req.Header.Set("Authorization", "Bearer "+token)
		}
		recorder := httptest.NewRecorder()
		mux.ServeHTTP(recorder, req)
		return recorder
	}
	// Rejected attempts use a different amount so a hidden write would make the
	// subsequent authorized request conflict rather than replay successfully.
	payload["amount_minor"] = 126
	t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", "")
	if got := call("synthetic-source-token").Code; got != http.StatusUnauthorized {
		t.Fatalf("missing credential configuration: expected 401, got %d", got)
	}
	duplicateConfig, _ := json.Marshal(map[string]string{source.String(): "synthetic-source-token", other.String(): "synthetic-source-token"})
	t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", string(duplicateConfig))
	if got := call("synthetic-source-token").Code; got != http.StatusUnauthorized {
		t.Fatalf("duplicate participant credentials: expected 401, got %d", got)
	}
	t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", string(config))
	for _, token := range []string{"", "wrong", "synthetic-other-token"} {
		if got := call(token).Code; got != http.StatusUnauthorized {
			t.Fatalf("wrong participant token: expected 401, got %d", got)
		}
	}
	payload["amount_minor"] = 125
	first := call("synthetic-source-token")
	if first.Code != http.StatusAccepted {
		t.Fatalf("initial binding: expected 202, got %d: %s", first.Code, first.Body.String())
	}
	lookup := httptest.NewRecorder()
	mux.ServeHTTP(lookup, httptest.NewRequest(http.MethodGet, "/internal/v1/transfers/"+transferID.String(), nil))
	if lookup.Code != http.StatusNotFound {
		t.Fatalf("binding alone must not create a settleable instruction: got %d", lookup.Code)
	}
	replay := call("synthetic-source-token")
	if replay.Code != http.StatusAccepted || replay.Body.String() != first.Body.String() {
		t.Fatalf("replay changed result: %d %s", replay.Code, replay.Body.String())
	}
	payload["source_account_id"] = uuid.New()
	if got := call("synthetic-source-token").Code; got != http.StatusConflict {
		t.Fatalf("changed source account: expected 409, got %d", got)
	}
	payload["source_account_id"] = sourceAccount
	payload["payment_fingerprint"] = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
	if got := call("synthetic-source-token").Code; got != http.StatusConflict {
		t.Fatalf("changed fingerprint: expected 409, got %d", got)
	}
	payload["payment_fingerprint"] = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
	payload["amount_minor"] = 126
	if got := call("synthetic-source-token").Code; got != http.StatusConflict {
		t.Fatalf("changed amount: expected 409, got %d", got)
	}
	payload["amount_minor"] = 125
	last := call("synthetic-source-token")
	if last.Code != http.StatusAccepted || last.Body.String() != first.Body.String() {
		t.Fatalf("conflict changed original binding: %d %s", last.Code, last.Body.String())
	}
	payload["transfer_id"] = uuid.New()
	payload["idempotency_key"] = "qr-concurrent-" + uuid.NewString()
	results := make(chan *httptest.ResponseRecorder, 8)
	for i := 0; i < cap(results); i++ {
		go func() { results <- call("synthetic-source-token") }()
	}
	var concurrentBody string
	for i := 0; i < cap(results); i++ {
		result := <-results
		if result.Code != http.StatusAccepted {
			t.Fatalf("concurrent replay: got %d: %s", result.Code, result.Body.String())
		}
		if i == 0 {
			concurrentBody = result.Body.String()
		} else if result.Body.String() != concurrentBody {
			t.Fatal("concurrent replay changed result")
		}
	}
	payload["transfer_id"] = uuid.New()
	payload["idempotency_key"] = "qr-conflict-" + uuid.NewString()
	firstBody, _ := json.Marshal(payload)
	payload["source_account_id"] = uuid.New()
	secondBody, _ := json.Marshal(payload)
	conflicts := make(chan int, 2)
	for _, body := range [][]byte{firstBody, secondBody} {
		go func(body []byte) {
			req := httptest.NewRequest(http.MethodPost, "/internal/v1/qr-instructions", bytes.NewReader(body))
			req.Header.Set("Authorization", "Bearer synthetic-source-token")
			response := httptest.NewRecorder()
			mux.ServeHTTP(response, req)
			conflicts <- response.Code
		}(body)
	}
	a, b := <-conflicts, <-conflicts
	if !((a == http.StatusAccepted && b == http.StatusConflict) || (b == http.StatusAccepted && a == http.StatusConflict)) {
		t.Fatalf("concurrent conflicting bindings: expected 202 and 409, got %d and %d", a, b)
	}
}

func TestQRInstructionMaterializationCreatesAndReplaysImmutableLink(t *testing.T) {
	url := os.Getenv("NETWORK_DB_URL")
	if url == "" {
		t.Skip("NETWORK_DB_URL required for Docker integration")
	}
	db, err := sql.Open("pgx", url)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if err := Migrate(context.Background(), db); err != nil {
		t.Fatal(err)
	}
	source, destination, sourceAccount, destinationAccount, clearingAccount, transferID, correlationID := uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New()
	claim := qrBindingRequest{
		ProtocolVersion:          "p22-qr-v1",
		TransferID:               transferID,
		IdempotencyKey:           "qr-link-" + uuid.NewString(),
		SourceParticipantID:      source,
		DestinationParticipantID: destination,
		SourceAccountID:          sourceAccount,
		DestinationAccountID:     destinationAccount,
		ClearingAccountID:        clearingAccount,
		AmountMinor:              125,
		Currency:                 "USD",
		PaymentFingerprint:       "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
		CorrelationID:            correlationID,
	}
	config, err := json.Marshal(map[string]string{source.String(): "synthetic-source-token", uuid.NewString(): "synthetic-other-token"})
	if err != nil {
		t.Fatal(err)
	}
	t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", string(config))
	mux := http.NewServeMux()
	NewHandler(NewStore(db)).Register(mux)
	claimBody, err := json.Marshal(claim)
	if err != nil {
		t.Fatal(err)
	}
	claimRequest := httptest.NewRequest(http.MethodPost, "/internal/v1/qr-instructions", bytes.NewReader(claimBody))
	claimRequest.Header.Set("Authorization", "Bearer synthetic-source-token")
	claimResponse := httptest.NewRecorder()
	mux.ServeHTTP(claimResponse, claimRequest)
	if claimResponse.Code != http.StatusAccepted {
		t.Fatalf("claim: expected 202, got %d: %s", claimResponse.Code, claimResponse.Body.String())
	}
	linkBody, err := json.Marshal(struct {
		TransferID          uuid.UUID `json:"transfer_id"`
		SourceParticipantID uuid.UUID `json:"source_participant_id"`
	}{TransferID: transferID, SourceParticipantID: source})
	if err != nil {
		t.Fatal(err)
	}
	materialize := func(token string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(http.MethodPost, "/internal/v1/qr-instruction-links", bytes.NewReader(linkBody))
		req.Header.Set("Authorization", "Bearer "+token)
		response := httptest.NewRecorder()
		mux.ServeHTTP(response, req)
		return response
	}
	if unauthorized := materialize("synthetic-other-token"); unauthorized.Code != http.StatusUnauthorized {
		t.Fatalf("cross-participant materialization: expected 401, got %d", unauthorized.Code)
	}
	first := materialize("synthetic-source-token")
	if first.Code != http.StatusAccepted {
		t.Fatalf("materialize: expected 202, got %d: %s", first.Code, first.Body.String())
	}
	var response struct {
		TransferID uuid.UUID `json:"transfer_id"`
		State      string    `json:"state"`
	}
	if err := json.Unmarshal(first.Body.Bytes(), &response); err != nil {
		t.Fatal(err)
	}
	if response.TransferID != transferID || response.State != "CREATED" {
		t.Fatalf("unexpected materialization response: %+v", response)
	}
	instructionRequest := httptest.NewRequest(http.MethodGet, "/internal/v1/transfers/"+transferID.String(), nil)
	instructionResponse := httptest.NewRecorder()
	mux.ServeHTTP(instructionResponse, instructionRequest)
	if instructionResponse.Code != http.StatusOK {
		t.Fatalf("materialized instruction: expected 200, got %d: %s", instructionResponse.Code, instructionResponse.Body.String())
	}
	var instruction Instruction
	if err := json.Unmarshal(instructionResponse.Body.Bytes(), &instruction); err != nil {
		t.Fatal(err)
	}
	if instruction.TransferID != transferID || instruction.State != "CREATED" || instruction.SourceParticipantID != source || instruction.AmountMinor != claim.AmountMinor || instruction.Currency != claim.Currency || instruction.CorrelationID != correlationID {
		t.Fatalf("instruction does not match claim: %+v", instruction)
	}
	if instruction.RequestHash != RequestHashWithAccounts(source, &destination, &destinationAccount, &clearingAccount, claim.AmountMinor, claim.Currency) {
		t.Fatalf("materialization changed legacy request hash: %s", instruction.RequestHash)
	}
	var version, fingerprint, digest string
	var linkedSourceAccount, linkedSourceParticipant uuid.UUID
	if err := db.QueryRowContext(context.Background(), `SELECT protocol_version,source_participant_id,source_account_id,payment_fingerprint::text,btrim(claim_digest::text) FROM qr_instruction_link WHERE transfer_id=$1`, transferID).Scan(&version, &linkedSourceParticipant, &linkedSourceAccount, &fingerprint, &digest); err != nil {
		t.Fatal(err)
	}
	if version != claim.ProtocolVersion || linkedSourceParticipant != source || linkedSourceAccount != sourceAccount || fingerprint != claim.PaymentFingerprint || digest == "" {
		t.Fatalf("QR link does not preserve claim identity: version=%q source=%s account=%s fingerprint=%q digest=%q", version, linkedSourceParticipant, linkedSourceAccount, fingerprint, digest)
	}
	var persistedKey uuid.UUID
	if err := db.QueryRowContext(context.Background(), `SELECT (request_payload->>'qr_key_id')::uuid FROM qr_source_binding WHERE transfer_id=$1`, transferID).Scan(&persistedKey); err != nil { t.Fatal(err) }
	if persistedKey == uuid.Nil { t.Fatal("QR owner key identity was not persisted") }
	replay := materialize("synthetic-source-token")
	if replay.Code != first.Code || replay.Body.String() != first.Body.String() {
		t.Fatalf("materialization replay changed result: %d %s", replay.Code, replay.Body.String())
	}
	concurrent := make(chan *httptest.ResponseRecorder, 8)
	for i := 0; i < cap(concurrent); i++ {
		go func() { concurrent <- materialize("synthetic-source-token") }()
	}
	for i := 0; i < cap(concurrent); i++ {
		result := <-concurrent
		if result.Code != http.StatusAccepted || result.Body.String() != first.Body.String() {
			t.Fatalf("concurrent materialization changed result: %d %s", result.Code, result.Body.String())
		}
	}
	var instructions, links int
	if err := db.QueryRowContext(context.Background(), `SELECT count(*) FROM transfer_instruction WHERE transfer_id=$1`, transferID).Scan(&instructions); err != nil {
		t.Fatal(err)
	}
	if err := db.QueryRowContext(context.Background(), `SELECT count(*) FROM qr_instruction_link WHERE transfer_id=$1`, transferID).Scan(&links); err != nil {
		t.Fatal(err)
	}
	if instructions != 1 || links != 1 {
		t.Fatalf("replay duplicated durable records: instructions=%d links=%d", instructions, links)
	}
	if _, err := db.ExecContext(context.Background(), `UPDATE qr_instruction_link SET payment_fingerprint=$1 WHERE transfer_id=$2`, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", transferID); err == nil {
		t.Fatal("QR instruction link update unexpectedly succeeded")
	}
	if _, err := db.ExecContext(context.Background(), `DELETE FROM qr_instruction_link WHERE transfer_id=$1`, transferID); err == nil {
		t.Fatal("QR instruction link delete unexpectedly succeeded")
	}
}
