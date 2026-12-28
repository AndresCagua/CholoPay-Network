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

	"github.com/google/uuid"
	_ "github.com/jackc/pgx/v5/stdlib"
)

func TestQRBindingNormalizesOmittedClearingBeforeDigestAndReplay(t *testing.T) {
	url := os.Getenv("NETWORK_DB_URL")
	if url == "" {
		t.Skip("NETWORK_DB_URL required for Docker integration")
	}
	db, err := sql.Open("pgx", url)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	ctx := context.Background()
	if err := Migrate(ctx, db); err != nil {
		t.Fatal(err)
	}

	source, destination := uuid.New(), uuid.New()
	sourceAccount, destinationAccount, resolved, changed := uuid.New(), uuid.New(), uuid.New(), uuid.New()
	transferID, correlation := uuid.New(), uuid.New()
	var invalidMappedTransfer uuid.UUID
	t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", `{"`+source.String()+`":"synthetic-source-token"}`)
	t.Setenv("QR_RECEIVER_CLEARING_ACCOUNT_IDS", `{"`+destination.String()+`":"`+resolved.String()+`"}`)
	mux := http.NewServeMux()
	NewHandler(NewStore(db)).Register(mux)

	payload := map[string]any{
		"protocol_version": "p22-qr-v1", "transfer_id": transferID, "idempotency_key": "normalize-" + uuid.NewString(),
		"source_participant_id": source, "destination_participant_id": destination,
		"source_account_id": sourceAccount, "destination_account_id": destinationAccount,
		"amount_minor": 125, "currency": "USD", "payment_fingerprint": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
		"correlation_id": correlation,
	}
	call := func(path string, body any) *httptest.ResponseRecorder {
		encoded, err := json.Marshal(body)
		if err != nil { t.Fatal(err) }
		req := httptest.NewRequest(http.MethodPost, path, bytes.NewReader(encoded))
		req.Header.Set("Authorization", "Bearer synthetic-source-token")
		response := httptest.NewRecorder()
		mux.ServeHTTP(response, req)
		return response
	}
	first := call("/internal/v1/qr-instructions", payload)
	if first.Code != http.StatusAccepted { t.Fatalf("omitted clearing: expected 202, got %d: %s", first.Code, first.Body.String()) }

	var storedPayload []byte
	var storedDigest string
	if err := db.QueryRowContext(ctx, `SELECT request_payload,btrim(request_digest::text) FROM qr_source_binding WHERE transfer_id=$1`, transferID).Scan(&storedPayload, &storedDigest); err != nil { t.Fatal(err) }
	var normalized qrBindingRequest
	if err := json.Unmarshal(storedPayload, &normalized); err != nil { t.Fatal(err) }
	if normalized.ClearingAccountID != resolved { t.Fatalf("claim was not normalized: got %s want %s", normalized.ClearingAccountID, resolved) }
	canonical, _ := json.Marshal(normalized)
	digest := sha256.Sum256(canonical)
	if storedDigest != hex.EncodeToString(digest[:]) { t.Fatalf("digest was computed before normalization: got %s want %s", storedDigest, hex.EncodeToString(digest[:])) }

	materialized := call("/internal/v1/qr-instruction-links", map[string]any{"transfer_id": transferID, "source_participant_id": source})
	if materialized.Code != http.StatusAccepted { t.Fatalf("materialize: expected 202, got %d: %s", materialized.Code, materialized.Body.String()) }
	var instructionClearing uuid.UUID
	if err := db.QueryRowContext(ctx, `SELECT clearing_account_id FROM transfer_instruction WHERE transfer_id=$1`, transferID).Scan(&instructionClearing); err != nil { t.Fatal(err) }
	if instructionClearing != resolved { t.Fatalf("materialized clearing changed: got %s want %s", instructionClearing, resolved) }

	t.Setenv("QR_RECEIVER_CLEARING_ACCOUNT_IDS", `{"`+destination.String()+`":"`+changed.String()+`"}`)
	replay := call("/internal/v1/qr-instruction-links", map[string]any{"transfer_id": transferID, "source_participant_id": source})
	if replay.Code != materialized.Code || replay.Body.String() != materialized.Body.String() { t.Fatalf("replay changed after operator config change: %d %s", replay.Code, replay.Body.String()) }
	if err := db.QueryRowContext(ctx, `SELECT clearing_account_id FROM transfer_instruction WHERE transfer_id=$1`, transferID).Scan(&instructionClearing); err != nil { t.Fatal(err) }
	if instructionClearing != resolved { t.Fatalf("replay changed durable clearing: got %s want %s", instructionClearing, resolved) }

	t.Setenv("QR_RECEIVER_CLEARING_ACCOUNT_IDS", `{"`+destination.String()+`":"`+resolved.String()+`"}`)
	payload["transfer_id"] = uuid.New()
	payload["idempotency_key"] = "mismatch-" + uuid.NewString()
	payload["clearing_account_id"] = changed
	mismatch := call("/internal/v1/qr-instructions", payload)
	if mismatch.Code != http.StatusServiceUnavailable { t.Fatalf("caller clearing mismatch: expected 503, got %d: %s", mismatch.Code, mismatch.Body.String()) }

	invalidMappedTransfer = uuid.New()
	payload["transfer_id"] = invalidMappedTransfer
	payload["idempotency_key"] = "invalid-mapped-clearing-" + uuid.NewString()
	delete(payload, "clearing_account_id")
	t.Setenv("QR_RECEIVER_CLEARING_ACCOUNT_IDS", `{"`+destination.String()+`":"`+destinationAccount.String()+`"}`)
	invalidMapped := call("/internal/v1/qr-instructions", payload)
	if invalidMapped.Code != http.StatusServiceUnavailable { t.Fatalf("receiver clearing mapped to destination account: expected 503, got %d: %s", invalidMapped.Code, invalidMapped.Body.String()) }
	var persisted int
	if err := db.QueryRowContext(ctx, `SELECT count(*) FROM qr_source_binding WHERE transfer_id=$1`, invalidMappedTransfer).Scan(&persisted); err != nil { t.Fatal(err) }
	if persisted != 0 { t.Fatalf("invalid receiver clearing claim was persisted: count=%d", persisted) }
}
