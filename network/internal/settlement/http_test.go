package settlement

import (
	"bytes"
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"github.com/cholopay/network/internal/instruction"
	"github.com/cholopay/network/internal/routing"
	"github.com/google/uuid"
	_ "github.com/jackc/pgx/v5/stdlib"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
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

func TestOperatorFundingExistingSettlementAccountIsAuthorizedAuditedAndIdempotent(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	ctx := context.Background()
	if err := routing.NewStore(db).Migrate(ctx); err != nil {
		t.Fatal(err)
	}
	networkID, participantID := uuid.New(), uuid.New()
	if err := routing.NewStore(db).RegisterNetwork(ctx, routing.Network{ID: networkID, Code: "funding-test-" + uuid.NewString(), Kind: "BANKING"}); err != nil {
		t.Fatal(err)
	}
	if err := routing.NewStore(db).RegisterParticipant(ctx, routing.Participant{ID: participantID, NetworkID: networkID, Code: "funding-participant-" + uuid.NewString()}); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, participantID, 0); err != nil {
		t.Fatal(err)
	}
	t.Setenv("OPERATOR_CONSOLE_TOKEN", "operator-test-token")
	t.Setenv("SETTLEMENT_OPERATOR_FUNDING_ENABLED", "false")
	mux := http.NewServeMux()
	NewHandler(store).Register(mux)
	idempotencyKey := "fund-existing-" + uuid.NewString()
	reason := "synthetic QR settlement test"
	fund := func(amount int64, key, authorization string) *httptest.ResponseRecorder {
		t.Helper()
		body, err := json.Marshal(operatorFundingRequest{AmountMinor: amount, Currency: "USD", Reason: reason})
		if err != nil {
			t.Fatal(err)
		}
		request := httptest.NewRequest(http.MethodPost, "/internal/v1/operator/settlement-accounts/"+participantID.String()+"/funding", bytes.NewReader(body))
		request.Header.Set("Idempotency-Key", key)
		if authorization != "" {
			request.Header.Set("Authorization", authorization)
		}
		response := httptest.NewRecorder()
		mux.ServeHTTP(response, request)
		return response
	}
	if response := fund(100000, idempotencyKey, ""); response.Code != http.StatusUnauthorized {
		t.Fatalf("unauthenticated funding: expected 401, got %d", response.Code)
	}
	if response := fund(100000, idempotencyKey, "Bearer operator-test-token"); response.Code != http.StatusNotFound {
		t.Fatalf("disabled operator funding: expected 404, got %d", response.Code)
	}
	t.Setenv("SETTLEMENT_OPERATOR_FUNDING_ENABLED", "true")
	if response := fund(maxOperatorFundingMinor+1, "fund-limit-"+uuid.NewString(), "Bearer operator-test-token"); response.Code != http.StatusBadRequest {
		t.Fatalf("funding over the configured cap: expected 400, got %d", response.Code)
	}
	reason = strings.Repeat("á", 257)
	if response := fund(100000, idempotencyKey, "Bearer operator-test-token"); response.Code != http.StatusBadRequest {
		t.Fatalf("257-character funding reason: expected 400, got %d: %s", response.Code, response.Body.String())
	}
	reason = strings.Repeat("á", 256)
	createdResponse := fund(100000, idempotencyKey, "Bearer operator-test-token")
	if createdResponse.Code != http.StatusCreated {
		t.Fatalf("operator funding: expected 201, got %d: %s", createdResponse.Code, createdResponse.Body.String())
	}
	var created operatorAccountResponse
	if err := json.NewDecoder(createdResponse.Body).Decode(&created); err != nil {
		t.Fatal(err)
	}
	if created.BalanceMinor != 100000 || created.FundingJournalID == uuid.Nil || created.OperationID == uuid.Nil {
		t.Fatalf("unexpected funding response: %+v", created)
	}
	replayResponse := fund(100000, idempotencyKey, "Bearer operator-test-token")
	if replayResponse.Code != http.StatusOK {
		t.Fatalf("exact funding replay: expected 200, got %d: %s", replayResponse.Code, replayResponse.Body.String())
	}
	var replay operatorAccountResponse
	if err := json.NewDecoder(replayResponse.Body).Decode(&replay); err != nil {
		t.Fatal(err)
	}
	if replay.BalanceMinor != created.BalanceMinor || replay.FundingJournalID != created.FundingJournalID {
		t.Fatalf("funding replay changed its result: first=%+v replay=%+v", created, replay)
	}
	if response := fund(100001, idempotencyKey, "Bearer operator-test-token"); response.Code != http.StatusConflict {
		t.Fatalf("conflicting funding replay: expected 409, got %d", response.Code)
	}
	account, err := store.SettlementAccount(ctx, participantID)
	if err != nil {
		t.Fatal(err)
	}
	if account.BalanceMinor != 100000 {
		t.Fatalf("funding should be applied once, got balance %d", account.BalanceMinor)
	}
	var operationCount, journalCount, entryCount int
	var debits, credits int64
	if err := db.QueryRowContext(ctx, `SELECT count(*) FROM settlement_funding_operation WHERE idempotency_key=$1`, idempotencyKey).Scan(&operationCount); err != nil {
		t.Fatal(err)
	}
	if err := db.QueryRowContext(ctx, `SELECT count(*) FROM settlement_funding_journal WHERE operation_id=$1`, created.OperationID).Scan(&journalCount); err != nil {
		t.Fatal(err)
	}
	if err := db.QueryRowContext(ctx, `SELECT count(*),coalesce(sum(amount_minor) FILTER (WHERE direction='DEBIT'),0),coalesce(sum(amount_minor) FILTER (WHERE direction='CREDIT'),0) FROM settlement_funding_entry WHERE journal_id=$1`, created.FundingJournalID).Scan(&entryCount, &debits, &credits); err != nil {
		t.Fatal(err)
	}
	if operationCount != 1 || journalCount != 1 || entryCount != 2 || debits != credits || debits != 100000 {
		t.Fatalf("funding ledger is not balanced or unique: operations=%d journals=%d entries=%d debits=%d credits=%d", operationCount, journalCount, entryCount, debits, credits)
	}
}

func TestSettleReadyOnceSkipsUnfundedOldInstructionsWithoutDiscardingThem(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	ctx := context.Background()
	routingStore := routing.NewStore(db)
	if err := routingStore.Migrate(ctx); err != nil {
		t.Fatal(err)
	}
	networkID := uuid.New()
	if err := routingStore.RegisterNetwork(ctx, routing.Network{ID: networkID, Code: "queue-test-" + uuid.NewString(), Kind: "BANKING"}); err != nil {
		t.Fatal(err)
	}
	blockedSource, blockedDestination, fundedSource, fundedDestination := uuid.New(), uuid.New(), uuid.New(), uuid.New()
	for _, participantID := range []uuid.UUID{blockedSource, blockedDestination, fundedSource, fundedDestination} {
		if err := routingStore.RegisterParticipant(ctx, routing.Participant{ID: participantID, NetworkID: networkID, Code: "queue-participant-" + uuid.NewString()}); err != nil {
			t.Fatal(err)
		}
	}
	blockedTransfer, fundedTransfer := uuid.New(), uuid.New()
	blockedDestinationAccount, blockedClearingAccount := uuid.New(), uuid.New()
	fundedDestinationAccount, fundedClearingAccount := uuid.New(), uuid.New()
	if err := store.CreateAccount(ctx, blockedSource, 0); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, blockedDestination, 0); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, fundedSource, 500); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, fundedDestination, 0); err != nil {
		t.Fatal(err)
	}
	readyInstruction(t, db, blockedTransfer, blockedSource, blockedDestination, 100, uuid.New(), blockedDestinationAccount, blockedClearingAccount)
	readyInstruction(t, db, fundedTransfer, fundedSource, fundedDestination, 100, uuid.New(), fundedDestinationAccount, fundedClearingAccount)

	processed, err := store.SettleReadyOnce(ctx)
	if err != nil || !processed {
		t.Fatalf("funded instruction should settle while an older one is unfunded: processed=%t err=%v", processed, err)
	}
	var blockedState string
	if err := db.QueryRowContext(ctx, `SELECT state FROM transfer_instruction WHERE transfer_id=$1`, blockedTransfer).Scan(&blockedState); err != nil {
		t.Fatal(err)
	}
	var blockedJournals int
	if err := db.QueryRowContext(ctx, `SELECT count(*) FROM settlement_journal WHERE transfer_id=$1`, blockedTransfer).Scan(&blockedJournals); err != nil {
		t.Fatal(err)
	}
	if blockedState != "READY_FOR_SETTLEMENT" || blockedJournals != 0 {
		t.Fatalf("unfunded instruction must remain untouched: state=%s journals=%d", blockedState, blockedJournals)
	}
	if _, err := db.ExecContext(ctx, `UPDATE settlement_account SET balance_minor=100 WHERE participant_id=$1`, blockedSource); err != nil {
		t.Fatal(err)
	}
	processed, err = store.SettleReadyOnce(ctx)
	if err != nil || !processed {
		t.Fatalf("previously unfunded instruction should settle after funds arrive: processed=%t err=%v", processed, err)
	}
	var settledState string
	if err := db.QueryRowContext(ctx, `SELECT state FROM transfer_instruction WHERE transfer_id=$1`, blockedTransfer).Scan(&settledState); err != nil {
		t.Fatal(err)
	}
	if settledState != "SETTLED" {
		t.Fatalf("funded retry should settle the deferred instruction, got %s", settledState)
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
	qrKeyID := uuid.New()
	payload, err := json.Marshal(map[string]any{"protocol_version": "p22-qr-v1", "transfer_id": transferID, "idempotency_key": "qr-evidence-key", "source_participant_id": source, "destination_participant_id": destination, "source_account_id": sourceAccount, "destination_account_id": destinationAccount, "clearing_account_id": clearingAccount, "amount_minor": 200, "currency": "USD", "payment_fingerprint": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "correlation_id": correlationID, "qr_kind": "STATIC", "qr_payload_hash": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", "qr_key_id": qrKeyID})
	if err != nil {
		t.Fatal(err)
	}
	claimDigest, err := instruction.QRBindingDigestFromJSON(payload)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := db.Exec(`INSERT INTO qr_source_binding (transfer_id,idempotency_key,source_participant_id,source_account_id,request_digest,request_payload) VALUES ($1,$2,$3,$4,$5,$6::jsonb)`, transferID, "qr-evidence-key", source, sourceAccount, claimDigest, string(payload)); err != nil {
		t.Fatal(err)
	}
	if _, err := db.Exec(`INSERT INTO qr_instruction_link (transfer_id,protocol_version,source_participant_id,source_account_id,payment_fingerprint,claim_digest) VALUES ($1,'p22-qr-v1',$2,$3,$4,$5)`, transferID, source, sourceAccount, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", claimDigest); err != nil {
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
	if _, err := store.EnqueueDelivery(context.Background(), transferID, destination, destinationAccount, clearingAccount); err != ErrDeliveryCaptureNotProven {
		t.Fatalf("QR delivery without payer capture should be blocked, got %v", err)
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
	if len(evidence.EvidenceHash) != 64 {
		t.Fatalf("central evidence must include a 64-character evidence hash, got %q", evidence.EvidenceHash)
	}
	capture := qrCaptureEvidenceRequest{TransferID: transferID, ProtocolVersion: "p22-qr-v1", SourceParticipantID: source,
		SourceAccountID: sourceAccount, DestinationParticipantID: destination, DestinationAccountID: destinationAccount,
		ClearingAccountID: clearingAccount, AmountMinor: 200, Currency: "USD",
		PaymentFingerprint: "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
		ClaimDigest:        evidence.ClaimDigest, InstructionRequestHash: evidence.InstructionRequestHash,
		CorrelationID: correlationID, ReservationID: uuid.New(), PayerBankJournalID: uuid.New(), CaptureID: uuid.New()}
	captureBody, err := json.Marshal(capture)
	if err != nil {
		t.Fatal(err)
	}
	captureRequest := httptest.NewRequest(http.MethodPost, "/internal/v1/settlements/"+transferID.String()+"/capture-evidence", bytes.NewReader(captureBody))
	captureRequest.Header.Set("Authorization", "Bearer synthetic-source-token")
	captureResponse := httptest.NewRecorder()
	mux.ServeHTTP(captureResponse, captureRequest)
	if captureResponse.Code != http.StatusCreated {
		t.Fatalf("first durable capture report: expected 201, got %d: %s", captureResponse.Code, captureResponse.Body.String())
	}
	captureReplay := httptest.NewRequest(http.MethodPost, "/internal/v1/settlements/"+transferID.String()+"/capture-evidence", bytes.NewReader(captureBody))
	captureReplay.Header.Set("Authorization", "Bearer synthetic-source-token")
	captureReplayResponse := httptest.NewRecorder()
	mux.ServeHTTP(captureReplayResponse, captureReplay)
	if captureReplayResponse.Code != http.StatusOK {
		t.Fatalf("exact capture replay: expected 200, got %d", captureReplayResponse.Code)
	}
	if err := store.EnqueueEligibleDeliveries(context.Background()); err != nil {
		t.Fatal(err)
	}
	var deliveryCount int
	if err := db.QueryRow(`SELECT count(*) FROM settlement_delivery WHERE transfer_id=$1`, transferID).Scan(&deliveryCount); err != nil {
		t.Fatal(err)
	}
	if deliveryCount != 1 {
		t.Fatalf("durable matching capture should enable one delivery, got %d", deliveryCount)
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

func TestQRClaimSameIdempotencyKeyCannotReplayAnotherTransfer(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	ctx := context.Background()
	source, destination := uuid.New(), uuid.New()
	firstTransfer, secondTransfer := uuid.New(), uuid.New()
	destinationAccount, clearingAccount, firstCorrelation, secondCorrelation, sourceAccount := uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New()
	if err := store.CreateAccount(ctx, source, 500); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, destination, 0); err != nil {
		t.Fatal(err)
	}
	readyInstruction(t, db, firstTransfer, source, destination, 100, firstCorrelation, destinationAccount, clearingAccount)
	readyInstruction(t, db, secondTransfer, source, destination, 100, secondCorrelation, destinationAccount, clearingAccount)
	if _, err := store.Settle(ctx, firstTransfer, source, destination, 100, "shared-cross-transfer-key", firstCorrelation, destinationAccount, clearingAccount); err != nil {
		t.Fatal(err)
	}
	claim := map[string]any{"protocol_version": "p22-qr-v1", "transfer_id": secondTransfer, "idempotency_key": "claim-shared-key", "source_participant_id": source, "destination_participant_id": destination, "source_account_id": sourceAccount, "destination_account_id": destinationAccount, "clearing_account_id": clearingAccount, "amount_minor": 100, "currency": "USD", "payment_fingerprint": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "correlation_id": secondCorrelation}
	payload, err := json.Marshal(claim)
	if err != nil {
		t.Fatal(err)
	}
	canonical, err := json.Marshal(struct {
		ProtocolVersion          string    `json:"protocol_version"`
		TransferID               uuid.UUID `json:"transfer_id"`
		IdempotencyKey           string    `json:"idempotency_key"`
		SourceParticipantID      uuid.UUID `json:"source_participant_id"`
		DestinationParticipantID uuid.UUID `json:"destination_participant_id"`
		SourceAccountID          uuid.UUID `json:"source_account_id"`
		DestinationAccountID     uuid.UUID `json:"destination_account_id"`
		ClearingAccountID        uuid.UUID `json:"clearing_account_id"`
		AmountMinor              int64     `json:"amount_minor"`
		Currency                 string    `json:"currency"`
		PaymentFingerprint       string    `json:"payment_fingerprint"`
		CorrelationID            uuid.UUID `json:"correlation_id"`
	}{"p22-qr-v1", secondTransfer, "claim-shared-key", source, destination, sourceAccount, destinationAccount, clearingAccount, 100, "USD", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", secondCorrelation})
	if err != nil {
		t.Fatal(err)
	}
	digest := sha256.Sum256(canonical)
	if _, err := db.ExecContext(ctx, `INSERT INTO qr_source_binding(transfer_id,idempotency_key,source_participant_id,source_account_id,request_digest,request_payload) VALUES ($1,$2,$3,$4,$5,$6::jsonb)`, secondTransfer, claim["idempotency_key"], source, sourceAccount, hex.EncodeToString(digest[:]), string(payload)); err != nil {
		t.Fatal(err)
	}
	t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", `{"`+source.String()+`":"synthetic-source-token"}`)
	body := []byte(`{"transfer_id":"` + secondTransfer.String() + `","source_participant_id":"` + source.String() + `","destination_participant_id":"` + destination.String() + `","amount_minor":100,"idempotency_key":"shared-cross-transfer-key","correlation_id":"` + secondCorrelation.String() + `","destination_account_id":"` + destinationAccount.String() + `","clearing_account_id":"` + clearingAccount.String() + `"}`)
	request := httptest.NewRequest(http.MethodPost, "/internal/v1/settlements", bytes.NewReader(body))
	request.Header.Set("Authorization", "Bearer synthetic-source-token")
	response := httptest.NewRecorder()
	mux := http.NewServeMux()
	NewHandler(store).Register(mux)
	mux.ServeHTTP(response, request)
	if response.Code != http.StatusConflict {
		t.Fatalf("cross-transfer same key: expected 409, got %d: %s", response.Code, response.Body.String())
	}
	var journals int
	if err := db.QueryRowContext(ctx, `SELECT count(*) FROM settlement_journal`).Scan(&journals); err != nil {
		t.Fatal(err)
	}
	var sourceBalance, destinationBalance int64
	if err := db.QueryRowContext(ctx, `SELECT balance_minor FROM settlement_account WHERE participant_id=$1`, source).Scan(&sourceBalance); err != nil {
		t.Fatal(err)
	}
	if err := db.QueryRowContext(ctx, `SELECT balance_minor FROM settlement_account WHERE participant_id=$1`, destination).Scan(&destinationBalance); err != nil {
		t.Fatal(err)
	}
	var state string
	if err := db.QueryRowContext(ctx, `SELECT state FROM transfer_instruction WHERE transfer_id=$1`, secondTransfer).Scan(&state); err != nil {
		t.Fatal(err)
	}
	if journals != 1 || sourceBalance != 400 || destinationBalance != 100 || state != "READY_FOR_SETTLEMENT" {
		t.Fatalf("cross-transfer replay mutated state: journals=%d source=%d destination=%d state=%s", journals, sourceBalance, destinationBalance, state)
	}
}

func TestPublicMaterializationRejectsExistingDelivery(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	ctx := context.Background()
	source, destination, transferID := uuid.New(), uuid.New(), uuid.New()
	destinationAccount, clearingAccount, sourceAccount, correlationID := uuid.New(), uuid.New(), uuid.New(), uuid.New()
	if err := store.CreateAccount(ctx, source, 500); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, destination, 0); err != nil {
		t.Fatal(err)
	}
	readyInstruction(t, db, transferID, source, destination, 100, correlationID, destinationAccount, clearingAccount)
	if _, err := store.Settle(ctx, transferID, source, destination, 100, "materialization-existing-delivery", correlationID, destinationAccount, clearingAccount); err != nil {
		t.Fatal(err)
	}
	if _, err := store.EnqueueDelivery(ctx, transferID, destination, destinationAccount, clearingAccount); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, `DELETE FROM transfer_instruction WHERE transfer_id=$1`, transferID); err != nil {
		t.Fatal(err)
	}
	claim := struct {
		ProtocolVersion          string    `json:"protocol_version"`
		TransferID               uuid.UUID `json:"transfer_id"`
		IdempotencyKey           string    `json:"idempotency_key"`
		SourceParticipantID      uuid.UUID `json:"source_participant_id"`
		DestinationParticipantID uuid.UUID `json:"destination_participant_id"`
		SourceAccountID          uuid.UUID `json:"source_account_id"`
		DestinationAccountID     uuid.UUID `json:"destination_account_id"`
		ClearingAccountID        uuid.UUID `json:"clearing_account_id"`
		AmountMinor              int64     `json:"amount_minor"`
		Currency                 string    `json:"currency"`
		PaymentFingerprint       string    `json:"payment_fingerprint"`
		CorrelationID            uuid.UUID `json:"correlation_id"`
	}{"p22-qr-v1", transferID, "materialize-existing-delivery-claim", source, destination, sourceAccount, destinationAccount, clearingAccount, 100, "USD", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", correlationID}
	payload, err := json.Marshal(claim)
	if err != nil {
		t.Fatal(err)
	}
	digest := sha256.Sum256(payload)
	if _, err := db.ExecContext(ctx, `INSERT INTO qr_source_binding(transfer_id,idempotency_key,source_participant_id,source_account_id,request_digest,request_payload) VALUES ($1,$2,$3,$4,$5,$6::jsonb)`, transferID, claim.IdempotencyKey, source, sourceAccount, hex.EncodeToString(digest[:]), string(payload)); err != nil {
		t.Fatal(err)
	}
	t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", `{"`+source.String()+`":"synthetic-source-token"}`)
	mux := http.NewServeMux()
	instruction.NewHandler(instruction.NewStore(db)).Register(mux)
	linkBody := []byte(`{"transfer_id":"` + transferID.String() + `","source_participant_id":"` + source.String() + `"}`)
	req := httptest.NewRequest(http.MethodPost, "/internal/v1/qr-instruction-links", bytes.NewReader(linkBody))
	req.Header.Set("Authorization", "Bearer synthetic-source-token")
	response := httptest.NewRecorder()
	mux.ServeHTTP(response, req)
	if response.Code != http.StatusConflict {
		t.Fatalf("materialization with existing delivery: expected 409, got %d: %s", response.Code, response.Body.String())
	}
	var links, deliveries, instructions, journals int
	if err := db.QueryRowContext(ctx, `SELECT count(*) FROM qr_instruction_link WHERE transfer_id=$1`, transferID).Scan(&links); err != nil {
		t.Fatal(err)
	}
	if err := db.QueryRowContext(ctx, `SELECT count(*) FROM settlement_delivery WHERE transfer_id=$1`, transferID).Scan(&deliveries); err != nil {
		t.Fatal(err)
	}
	if err := db.QueryRowContext(ctx, `SELECT count(*) FROM transfer_instruction WHERE transfer_id=$1`, transferID).Scan(&instructions); err != nil {
		t.Fatal(err)
	}
	if err := db.QueryRowContext(ctx, `SELECT count(*) FROM settlement_journal WHERE transfer_id=$1`, transferID).Scan(&journals); err != nil {
		t.Fatal(err)
	}
	if links != 0 || deliveries != 1 || instructions != 0 || journals != 1 {
		t.Fatalf("materialization mutated existing delivery state: links=%d deliveries=%d instructions=%d journals=%d", links, deliveries, instructions, journals)
	}
}

func TestQRClaimAndDeliveryCommitOrderingsAreSerialized(t *testing.T) {
	cases := []struct {
		name       string
		claimFirst bool
		automatic  bool
	}{
		{name: "claim-first-direct", claimFirst: true},
		{name: "delivery-first-direct", claimFirst: false},
		{name: "claim-first-automatic", claimFirst: true, automatic: true},
		{name: "delivery-first-automatic", claimFirst: false, automatic: true},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			db, store := testStore(t)
			defer db.Close()
			ctx := context.Background()
			source, receiver, transferID := uuid.New(), uuid.New(), uuid.New()
			destinationAccount, clearingAccount, sourceAccount, correlationID := uuid.New(), uuid.New(), uuid.New(), uuid.New()
			if err := store.CreateAccount(ctx, source, 500); err != nil {
				t.Fatal(err)
			}
			if err := store.CreateAccount(ctx, receiver, 0); err != nil {
				t.Fatal(err)
			}
			readyInstruction(t, db, transferID, source, receiver, 100, correlationID, destinationAccount, clearingAccount)
			if _, err := store.Settle(ctx, transferID, source, receiver, 100, "ordering-"+tc.name, correlationID, destinationAccount, clearingAccount); err != nil {
				t.Fatal(err)
			}
			claim := map[string]any{"protocol_version": "p22-qr-v1", "transfer_id": transferID, "idempotency_key": "ordering-claim-" + tc.name, "source_participant_id": source, "destination_participant_id": receiver, "source_account_id": sourceAccount, "destination_account_id": destinationAccount, "clearing_account_id": clearingAccount, "amount_minor": 100, "currency": "USD", "payment_fingerprint": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "correlation_id": correlationID}
			t.Setenv("QR_RECEIVER_CLEARING_ACCOUNT_IDS", `{"`+receiver.String()+`":"`+clearingAccount.String()+`"}`)
			claimBody, err := json.Marshal(claim)
			if err != nil {
				t.Fatal(err)
			}
			t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", `{"`+source.String()+`":"synthetic-source-token"}`)
			mux := http.NewServeMux()
			instruction.NewHandler(instruction.NewStore(db)).Register(mux)
			createClaim := func() *httptest.ResponseRecorder {
				req := httptest.NewRequest(http.MethodPost, "/internal/v1/qr-instructions", bytes.NewReader(claimBody))
				req.Header.Set("Authorization", "Bearer synthetic-source-token")
				response := httptest.NewRecorder()
				mux.ServeHTTP(response, req)
				return response
			}
			if tc.claimFirst {
				response := createClaim()
				if response.Code != http.StatusAccepted {
					t.Fatalf("claim-first: expected 202, got %d: %s", response.Code, response.Body.String())
				}
			} else if tc.automatic {
				if err := store.EnqueueEligibleDeliveries(ctx); err != nil {
					t.Fatal(err)
				}
			} else {
				if _, err := store.EnqueueDelivery(ctx, transferID, receiver, destinationAccount, clearingAccount); err != nil {
					t.Fatal(err)
				}
			}
			if tc.claimFirst {
				var err error
				if tc.automatic {
					err = store.EnqueueEligibleDeliveries(ctx)
				} else {
					_, err = store.EnqueueDelivery(ctx, transferID, receiver, destinationAccount, clearingAccount)
					if err != ErrDeliveryCaptureNotProven {
						t.Fatalf("claim-first direct guard: got %v", err)
					}
					err = nil
				}
				if err != nil {
					t.Fatalf("claim-first delivery path: %v", err)
				}
			} else {
				response := createClaim()
				if response.Code != http.StatusConflict {
					t.Fatalf("delivery-first claim: expected 409, got %d: %s", response.Code, response.Body.String())
				}
			}
			var bindings, deliveries int
			if err := db.QueryRowContext(ctx, `SELECT count(*) FROM qr_source_binding WHERE transfer_id=$1`, transferID).Scan(&bindings); err != nil {
				t.Fatal(err)
			}
			if err := db.QueryRowContext(ctx, `SELECT count(*) FROM settlement_delivery WHERE transfer_id=$1`, transferID).Scan(&deliveries); err != nil {
				t.Fatal(err)
			}
			var state string
			if err := db.QueryRowContext(ctx, `SELECT state FROM transfer_instruction WHERE transfer_id=$1`, transferID).Scan(&state); err != nil {
				t.Fatal(err)
			}
			if tc.claimFirst {
				if bindings != 1 || deliveries != 0 || state != "SETTLED" {
					t.Fatalf("claim-first invariant failed: bindings=%d deliveries=%d state=%s", bindings, deliveries, state)
				}
			} else if bindings != 0 || deliveries != 1 || state != "CREDIT_PENDING" {
				t.Fatalf("delivery-first invariant failed: bindings=%d deliveries=%d state=%s", bindings, deliveries, state)
			}
		})
	}
}

func TestOverlappingClaimAndDeliveryHaveOneSerializedWinner(t *testing.T) {
	for _, automatic := range []bool{false, true} {
		t.Run(map[bool]string{false: "direct", true: "automatic"}[automatic], func(t *testing.T) {
			db, store := testStore(t)
			defer db.Close()
			ctx := context.Background()
			source, receiver, transferID := uuid.New(), uuid.New(), uuid.New()
			destinationAccount, clearingAccount, sourceAccount, correlationID := uuid.New(), uuid.New(), uuid.New(), uuid.New()
			if err := store.CreateAccount(ctx, source, 500); err != nil {
				t.Fatal(err)
			}
			if err := store.CreateAccount(ctx, receiver, 0); err != nil {
				t.Fatal(err)
			}
			readyInstruction(t, db, transferID, source, receiver, 100, correlationID, destinationAccount, clearingAccount)
			if _, err := store.Settle(ctx, transferID, source, receiver, 100, "overlap-"+transferID.String(), correlationID, destinationAccount, clearingAccount); err != nil {
				t.Fatal(err)
			}
			claim := struct {
				ProtocolVersion          string    `json:"protocol_version"`
				TransferID               uuid.UUID `json:"transfer_id"`
				IdempotencyKey           string    `json:"idempotency_key"`
				SourceParticipantID      uuid.UUID `json:"source_participant_id"`
				DestinationParticipantID uuid.UUID `json:"destination_participant_id"`
				SourceAccountID          uuid.UUID `json:"source_account_id"`
				DestinationAccountID     uuid.UUID `json:"destination_account_id"`
				ClearingAccountID        uuid.UUID `json:"clearing_account_id"`
				AmountMinor              int64     `json:"amount_minor"`
				Currency                 string    `json:"currency"`
				PaymentFingerprint       string    `json:"payment_fingerprint"`
				CorrelationID            uuid.UUID `json:"correlation_id"`
			}{"p22-qr-v1", transferID, "overlap-claim-" + transferID.String(), source, receiver, sourceAccount, destinationAccount, clearingAccount, 100, "USD", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", correlationID}
			t.Setenv("QR_RECEIVER_CLEARING_ACCOUNT_IDS", `{"`+receiver.String()+`":"`+clearingAccount.String()+`"}`)
			claimBody, err := json.Marshal(claim)
			if err != nil {
				t.Fatal(err)
			}
			t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", `{"`+source.String()+`":"synthetic-source-token"}`)
			mux := http.NewServeMux()
			instruction.NewHandler(instruction.NewStore(db)).Register(mux)
			start := make(chan struct{})
			claimResult := make(chan int, 1)
			deliveryResult := make(chan error, 1)
			go func() {
				<-start
				req := httptest.NewRequest(http.MethodPost, "/internal/v1/qr-instructions", bytes.NewReader(claimBody))
				req.Header.Set("Authorization", "Bearer synthetic-source-token")
				response := httptest.NewRecorder()
				mux.ServeHTTP(response, req)
				claimResult <- response.Code
			}()
			go func() {
				<-start
				if automatic {
					deliveryResult <- store.EnqueueEligibleDeliveries(ctx)
				} else {
					_, err := store.EnqueueDelivery(ctx, transferID, receiver, destinationAccount, clearingAccount)
					deliveryResult <- err
				}
			}()
			close(start)
			claimCode, deliveryErr := <-claimResult, <-deliveryResult
			if claimCode == http.StatusAccepted {
				if deliveryErr != nil && deliveryErr != ErrDeliveryCaptureNotProven {
					t.Fatalf("claim winner delivery error: %v", deliveryErr)
				}
			} else if claimCode == http.StatusConflict {
				if deliveryErr != nil {
					t.Fatalf("delivery winner error: %v", deliveryErr)
				}
			} else {
				t.Fatalf("unexpected claim status: %d", claimCode)
			}
			var bindings, deliveries int
			if err := db.QueryRowContext(ctx, `SELECT count(*) FROM qr_source_binding WHERE transfer_id=$1`, transferID).Scan(&bindings); err != nil {
				t.Fatal(err)
			}
			if err := db.QueryRowContext(ctx, `SELECT count(*) FROM settlement_delivery WHERE transfer_id=$1`, transferID).Scan(&deliveries); err != nil {
				t.Fatal(err)
			}
			var state string
			if err := db.QueryRowContext(ctx, `SELECT state FROM transfer_instruction WHERE transfer_id=$1`, transferID).Scan(&state); err != nil {
				t.Fatal(err)
			}
			if claimCode == http.StatusAccepted && (bindings != 1 || deliveries != 0 || state != "SETTLED") {
				t.Fatalf("claim winner invariant: bindings=%d deliveries=%d state=%s", bindings, deliveries, state)
			}
			if claimCode == http.StatusConflict && (bindings != 0 || deliveries != 1 || state != "CREDIT_PENDING") {
				t.Fatalf("delivery winner invariant: bindings=%d deliveries=%d state=%s", bindings, deliveries, state)
			}
		})
	}
}

func waitForQRAdvisoryWaiter(ctx context.Context, db *sql.DB, holderPID, database, classID, objectID, objectSubID int64) error {
	for {
		var waiting int
		if err := db.QueryRowContext(ctx, `SELECT count(*) FROM pg_locks WHERE locktype='advisory' AND database=$1 AND classid=$2 AND objid=$3 AND objsubid=$4 AND pid<>$5 AND granted=false`, database, classID, objectID, objectSubID, holderPID).Scan(&waiting); err != nil {
			return err
		}
		if waiting > 0 {
			return nil
		}
		select {
		case <-ctx.Done():
			return fmt.Errorf("timed out waiting for a PostgreSQL advisory-lock waiter for holder pid %d lock (%d,%d,%d,%d): %w", holderPID, database, classID, objectID, objectSubID, ctx.Err())
		case <-time.After(10 * time.Millisecond):
		}
	}
}

func runUnderHeldQRAdvisoryLock(t *testing.T, db *sql.DB, transferID uuid.UUID, operation func() error) error {
	t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	conn, err := db.Conn(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	tx, err := conn.BeginTx(ctx, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer tx.Rollback()
	if _, err := tx.ExecContext(ctx, `SELECT pg_advisory_xact_lock(hashtext($1))`, "qr-instruction-link:"+transferID.String()); err != nil {
		t.Fatal(err)
	}
	var holderPID, database, classID, objectID, objectSubID int64
	if err := tx.QueryRowContext(ctx, `SELECT pg_backend_pid()`).Scan(&holderPID); err != nil {
		t.Fatal(err)
	}
	if err := db.QueryRowContext(ctx, `SELECT database,classid,objid,objsubid FROM pg_locks WHERE pid=$1 AND locktype='advisory' AND granted=true LIMIT 1`, holderPID).Scan(&database, &classID, &objectID, &objectSubID); err != nil {
		t.Fatal(err)
	}
	result := make(chan error, 1)
	go func() { result <- operation() }()
	if err := waitForQRAdvisoryWaiter(ctx, db, holderPID, database, classID, objectID, objectSubID); err != nil {
		_ = tx.Rollback()
		select {
		case <-result:
		case <-time.After(time.Second):
		}
		t.Fatal(err)
	}
	if err := tx.Commit(); err != nil {
		t.Fatal(err)
	}
	select {
	case resultErr := <-result:
		return resultErr
	case <-ctx.Done():
		t.Fatal(fmt.Errorf("operation did not finish after advisory lock release: %w", ctx.Err()))
		return ctx.Err()
	}
}

func TestQRAdvisoryLockContentionIsObservedForClaimDeliveryAndMaterialization(t *testing.T) {
	// Automatic enqueue intentionally filters QR bindings before calling EnqueueDelivery;
	// its filtering and final recheck are covered by the public ordering tests below.
	for _, automatic := range []bool{false} {
		t.Run(map[bool]string{false: "direct"}[automatic], func(t *testing.T) {
			db, store := testStore(t)
			defer db.Close()
			ctx := context.Background()
			source, receiver, transferID := uuid.New(), uuid.New(), uuid.New()
			destinationAccount, clearingAccount, sourceAccount, correlationID := uuid.New(), uuid.New(), uuid.New(), uuid.New()
			if err := store.CreateAccount(ctx, source, 500); err != nil {
				t.Fatal(err)
			}
			if err := store.CreateAccount(ctx, receiver, 0); err != nil {
				t.Fatal(err)
			}
			readyInstruction(t, db, transferID, source, receiver, 100, correlationID, destinationAccount, clearingAccount)
			if _, err := store.Settle(ctx, transferID, source, receiver, 100, "lock-claim-"+transferID.String(), correlationID, destinationAccount, clearingAccount); err != nil {
				t.Fatal(err)
			}
			claim := struct {
				ProtocolVersion          string    `json:"protocol_version"`
				TransferID               uuid.UUID `json:"transfer_id"`
				IdempotencyKey           string    `json:"idempotency_key"`
				SourceParticipantID      uuid.UUID `json:"source_participant_id"`
				DestinationParticipantID uuid.UUID `json:"destination_participant_id"`
				SourceAccountID          uuid.UUID `json:"source_account_id"`
				DestinationAccountID     uuid.UUID `json:"destination_account_id"`
				ClearingAccountID        uuid.UUID `json:"clearing_account_id"`
				AmountMinor              int64     `json:"amount_minor"`
				Currency                 string    `json:"currency"`
				PaymentFingerprint       string    `json:"payment_fingerprint"`
				CorrelationID            uuid.UUID `json:"correlation_id"`
			}{"p22-qr-v1", transferID, "lock-claim-" + transferID.String(), source, receiver, sourceAccount, destinationAccount, clearingAccount, 100, "USD", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", correlationID}
			t.Setenv("QR_RECEIVER_CLEARING_ACCOUNT_IDS", `{"`+receiver.String()+`":"`+clearingAccount.String()+`"}`)
			claimBody, err := json.Marshal(claim)
			if err != nil {
				t.Fatal(err)
			}
			t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", `{"`+source.String()+`":"synthetic-source-token"}`)
			mux := http.NewServeMux()
			instruction.NewHandler(instruction.NewStore(db)).Register(mux)
			claimErr := runUnderHeldQRAdvisoryLock(t, db, transferID, func() error {
				req := httptest.NewRequest(http.MethodPost, "/internal/v1/qr-instructions", bytes.NewReader(claimBody))
				req.Header.Set("Authorization", "Bearer synthetic-source-token")
				response := httptest.NewRecorder()
				mux.ServeHTTP(response, req)
				if response.Code != http.StatusAccepted {
					return fmt.Errorf("claim status %d: %s", response.Code, response.Body.String())
				}
				return nil
			})
			if claimErr != nil {
				t.Fatal(claimErr)
			}
			deliveryErr := runUnderHeldQRAdvisoryLock(t, db, transferID, func() error {
				if automatic {
					return store.EnqueueEligibleDeliveries(ctx)
				}
				_, err := store.EnqueueDelivery(ctx, transferID, receiver, destinationAccount, clearingAccount)
				return err
			})
			if deliveryErr != ErrDeliveryCaptureNotProven {
				t.Fatalf("delivery after lock-verified claim: %v", deliveryErr)
			}
		})
	}
	{
		db, store := testStore(t)
		defer db.Close()
		ctx := context.Background()
		source, receiver, transferID := uuid.New(), uuid.New(), uuid.New()
		destinationAccount, clearingAccount, sourceAccount, correlationID := uuid.New(), uuid.New(), uuid.New(), uuid.New()
		if err := store.CreateAccount(ctx, source, 500); err != nil {
			t.Fatal(err)
		}
		if err := store.CreateAccount(ctx, receiver, 0); err != nil {
			t.Fatal(err)
		}
		readyInstruction(t, db, transferID, source, receiver, 100, correlationID, destinationAccount, clearingAccount)
		if _, err := store.Settle(ctx, transferID, source, receiver, 100, "lock-materialize-"+transferID.String(), correlationID, destinationAccount, clearingAccount); err != nil {
			t.Fatal(err)
		}
		if _, err := store.EnqueueDelivery(ctx, transferID, receiver, destinationAccount, clearingAccount); err != nil {
			t.Fatal(err)
		}
		claim := struct {
			ProtocolVersion          string    `json:"protocol_version"`
			TransferID               uuid.UUID `json:"transfer_id"`
			IdempotencyKey           string    `json:"idempotency_key"`
			SourceParticipantID      uuid.UUID `json:"source_participant_id"`
			DestinationParticipantID uuid.UUID `json:"destination_participant_id"`
			SourceAccountID          uuid.UUID `json:"source_account_id"`
			DestinationAccountID     uuid.UUID `json:"destination_account_id"`
			ClearingAccountID        uuid.UUID `json:"clearing_account_id"`
			AmountMinor              int64     `json:"amount_minor"`
			Currency                 string    `json:"currency"`
			PaymentFingerprint       string    `json:"payment_fingerprint"`
			CorrelationID            uuid.UUID `json:"correlation_id"`
		}{"p22-qr-v1", transferID, "lock-materialize-claim", source, receiver, sourceAccount, destinationAccount, clearingAccount, 100, "USD", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", correlationID}
		payload, err := json.Marshal(claim)
		if err != nil {
			t.Fatal(err)
		}
		digest := sha256.Sum256(payload)
		if _, err := db.ExecContext(ctx, `INSERT INTO qr_source_binding(transfer_id,idempotency_key,source_participant_id,source_account_id,request_digest,request_payload) VALUES ($1,$2,$3,$4,$5,$6::jsonb)`, transferID, claim.IdempotencyKey, source, sourceAccount, hex.EncodeToString(digest[:]), string(payload)); err != nil {
			t.Fatal(err)
		}
		t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", `{"`+source.String()+`":"synthetic-source-token"}`)
		mux := http.NewServeMux()
		instruction.NewHandler(instruction.NewStore(db)).Register(mux)
		linkBody := []byte(`{"transfer_id":"` + transferID.String() + `","source_participant_id":"` + source.String() + `"}`)
		materializeErr := runUnderHeldQRAdvisoryLock(t, db, transferID, func() error {
			req := httptest.NewRequest(http.MethodPost, "/internal/v1/qr-instruction-links", bytes.NewReader(linkBody))
			req.Header.Set("Authorization", "Bearer synthetic-source-token")
			response := httptest.NewRecorder()
			mux.ServeHTTP(response, req)
			if response.Code != http.StatusConflict {
				return fmt.Errorf("materialization status %d: %s", response.Code, response.Body.String())
			}
			return nil
		})
		if materializeErr != nil {
			t.Fatal(materializeErr)
		}
		var links, deliveries int
		if err := db.QueryRowContext(ctx, `SELECT count(*) FROM qr_instruction_link WHERE transfer_id=$1`, transferID).Scan(&links); err != nil {
			t.Fatal(err)
		}
		if err := db.QueryRowContext(ctx, `SELECT count(*) FROM settlement_delivery WHERE transfer_id=$1`, transferID).Scan(&deliveries); err != nil {
			t.Fatal(err)
		}
		if links != 0 || deliveries != 1 {
			t.Fatalf("materialization contention mutated state: links=%d deliveries=%d", links, deliveries)
		}
	}
}

func TestQRClaimOnlySettlementIsRejectedWithoutMutation(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	ctx := context.Background()
	source, destination, transferID := uuid.New(), uuid.New(), uuid.New()
	destinationAccount, clearingAccount, sourceAccount, correlationID := uuid.New(), uuid.New(), uuid.New(), uuid.New()
	if err := store.CreateAccount(ctx, source, 500); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, destination, 0); err != nil {
		t.Fatal(err)
	}
	readyInstruction(t, db, transferID, source, destination, 200, correlationID, destinationAccount, clearingAccount)
	claim := map[string]any{"protocol_version": "p22-qr-v1", "transfer_id": transferID, "idempotency_key": "claim-only-" + uuid.NewString(), "source_participant_id": source, "destination_participant_id": destination, "source_account_id": sourceAccount, "destination_account_id": destinationAccount, "clearing_account_id": clearingAccount, "amount_minor": 200, "currency": "USD", "payment_fingerprint": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "correlation_id": correlationID}
	payload, err := json.Marshal(claim)
	if err != nil {
		t.Fatal(err)
	}
	digest := sha256.Sum256(payload)
	if _, err := db.ExecContext(ctx, `INSERT INTO qr_source_binding(transfer_id,idempotency_key,source_participant_id,source_account_id,request_digest,request_payload) VALUES ($1,$2,$3,$4,$5,$6::jsonb)`, transferID, claim["idempotency_key"], source, sourceAccount, hex.EncodeToString(digest[:]), string(payload)); err != nil {
		t.Fatal(err)
	}
	t.Setenv("QR_INSTRUCTION_PARTICIPANT_TOKENS", `{"`+source.String()+`":"synthetic-source-token"}`)
	mux := http.NewServeMux()
	NewHandler(store).Register(mux)
	request := httptest.NewRequest(http.MethodPost, "/internal/v1/settlements", bytes.NewReader([]byte(`{"transfer_id":"`+transferID.String()+`","source_participant_id":"`+source.String()+`","destination_participant_id":"`+destination.String()+`","amount_minor":200,"idempotency_key":"claim-only-settlement","correlation_id":"`+correlationID.String()+`","destination_account_id":"`+destinationAccount.String()+`","clearing_account_id":"`+clearingAccount.String()+`"}`)))
	request.Header.Set("Authorization", "Bearer synthetic-source-token")
	response := httptest.NewRecorder()
	mux.ServeHTTP(response, request)
	if response.Code != http.StatusUnprocessableEntity {
		t.Fatalf("claim-only settlement: expected 422, got %d: %s", response.Code, response.Body.String())
	}
	var journals int
	if err := db.QueryRowContext(ctx, `SELECT count(*) FROM settlement_journal WHERE transfer_id=$1`, transferID).Scan(&journals); err != nil {
		t.Fatal(err)
	}
	var sourceBalance, destinationBalance int64
	if err := db.QueryRowContext(ctx, `SELECT balance_minor FROM settlement_account WHERE participant_id=$1`, source).Scan(&sourceBalance); err != nil {
		t.Fatal(err)
	}
	if err := db.QueryRowContext(ctx, `SELECT balance_minor FROM settlement_account WHERE participant_id=$1`, destination).Scan(&destinationBalance); err != nil {
		t.Fatal(err)
	}
	var state string
	if err := db.QueryRowContext(ctx, `SELECT state FROM transfer_instruction WHERE transfer_id=$1`, transferID).Scan(&state); err != nil {
		t.Fatal(err)
	}
	if journals != 0 || sourceBalance != 500 || destinationBalance != 0 || state != "READY_FOR_SETTLEMENT" {
		t.Fatalf("claim-only settlement mutated state: journals=%d source=%d destination=%d state=%s", journals, sourceBalance, destinationBalance, state)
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
