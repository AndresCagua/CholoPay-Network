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
	payload := map[string]any{"protocol_version": "p22-qr-v1", "transfer_id": transferID, "idempotency_key": "qr-" + uuid.NewString(), "source_participant_id": source, "destination_participant_id": destination, "source_account_id": sourceAccount, "destination_account_id": destinationAccount, "clearing_account_id": clearingAccount, "amount_minor": 125, "currency": "USD", "payment_fingerprint": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "correlation_id": uuid.New()}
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
