package settlement

import (
	"context"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"time"

	"github.com/cholopay/network/internal/instruction"
	"github.com/cholopay/network/internal/transfer"
	"github.com/google/uuid"
	_ "github.com/jackc/pgx/v5/stdlib"
	"testing"
)

func TestDispatcherRecoversTransientKeyFileReadFailureButRejectsInvalidKey(t *testing.T) {
	t.Run("transient read recovers on later dispatch", func(t *testing.T) {
		db, store := testStore(t)
		defer db.Close()
		ctx := context.Background()
		source, receiver, transferID := uuid.New(), uuid.New(), uuid.New()
		if err := store.CreateAccount(ctx, source, 500); err != nil {
			t.Fatal(err)
		}
		if err := store.CreateAccount(ctx, receiver, 0); err != nil {
			t.Fatal(err)
		}
		instructions := instruction.NewStore(db)
		if _, err := instructions.Create(ctx, instruction.Instruction{TransferID: transferID, IdempotencyKey: "transient-key-file", SourceParticipantID: source, DestinationParticipantID: &receiver, AmountMinor: 100, Currency: "USD", CorrelationID: uuid.New()}); err != nil {
			t.Fatal(err)
		}
		for _, state := range []transfer.State{transfer.Validating, transfer.FundsReserved, transfer.ReadyForSettlement} {
			if err := instructions.Advance(ctx, transferID, state, uuid.New()); err != nil {
				t.Fatal(err)
			}
		}
		if _, err := store.Settle(ctx, transferID, source, receiver, 100, "transient-key-file-settlement", uuid.New()); err != nil {
			t.Fatal(err)
		}
		keyPath := filepath.Join(t.TempDir(), "receiver-keys.json")
		server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(http.StatusOK) }))
		defer server.Close()
		dispatcher := &DeliveryDispatcher{Store: store, Client: server.Client(), ReceiverTargets: map[uuid.UUID]ReceiverTarget{receiver: {URL: server.URL, SecretFile: keyPath}}, Lease: time.Minute}
		if handled, err := dispatcher.DispatchOnce(ctx); err != nil || !handled {
			t.Fatalf("first dispatch: handled=%v err=%v", handled, err)
		}
		var state, failureCode string
		if err := db.QueryRowContext(ctx, "SELECT state,COALESCE(failure_code,'') FROM settlement_delivery WHERE transfer_id=$1", transferID).Scan(&state, &failureCode); err != nil {
			t.Fatal(err)
		}
		if state != "PENDING" || failureCode != "" {
			t.Fatalf("transient read became terminal: state=%s failure=%s", state, failureCode)
		}
		if err := os.WriteFile(keyPath, []byte(`{"active":"recovered-secret"}`), 0600); err != nil {
			t.Fatal(err)
		}
		if _, err := db.ExecContext(ctx, "UPDATE settlement_delivery SET next_attempt_at=CURRENT_TIMESTAMP WHERE transfer_id=$1", transferID); err != nil {
			t.Fatal(err)
		}
		if handled, err := dispatcher.DispatchOnce(ctx); err != nil || !handled {
			t.Fatalf("later dispatch: handled=%v err=%v", handled, err)
		}
		if err := db.QueryRowContext(ctx, "SELECT state FROM settlement_delivery WHERE transfer_id=$1", transferID).Scan(&state); err != nil {
			t.Fatal(err)
		}
		if state != "APPLIED" {
			t.Fatalf("later dispatch did not recover: state=%s", state)
		}
	})
	t.Run("malformed key remains terminal", func(t *testing.T) {
		db, store := testStore(t)
		defer db.Close()
		ctx := context.Background()
		source, receiver, transferID := uuid.New(), uuid.New(), uuid.New()
		if err := store.CreateAccount(ctx, source, 500); err != nil {
			t.Fatal(err)
		}
		if err := store.CreateAccount(ctx, receiver, 0); err != nil {
			t.Fatal(err)
		}
		instructions := instruction.NewStore(db)
		if _, err := instructions.Create(ctx, instruction.Instruction{TransferID: transferID, IdempotencyKey: "invalid-key-file", SourceParticipantID: source, DestinationParticipantID: &receiver, AmountMinor: 100, Currency: "USD", CorrelationID: uuid.New()}); err != nil {
			t.Fatal(err)
		}
		for _, state := range []transfer.State{transfer.Validating, transfer.FundsReserved, transfer.ReadyForSettlement} {
			if err := instructions.Advance(ctx, transferID, state, uuid.New()); err != nil {
				t.Fatal(err)
			}
		}
		if _, err := store.Settle(ctx, transferID, source, receiver, 100, "invalid-key-file-settlement", uuid.New()); err != nil {
			t.Fatal(err)
		}
		keyPath := filepath.Join(t.TempDir(), "receiver-keys.json")
		if err := os.WriteFile(keyPath, []byte(`{"active":7}`), 0600); err != nil {
			t.Fatal(err)
		}
		server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { w.WriteHeader(http.StatusOK) }))
		defer server.Close()
		dispatcher := &DeliveryDispatcher{Store: store, Client: server.Client(), ReceiverTargets: map[uuid.UUID]ReceiverTarget{receiver: {URL: server.URL, SecretFile: keyPath}}, Lease: time.Minute}
		if handled, err := dispatcher.DispatchOnce(ctx); err != nil || !handled {
			t.Fatalf("dispatch: handled=%v err=%v", handled, err)
		}
		var state, failureCode string
		if err := db.QueryRowContext(ctx, "SELECT state,failure_code FROM settlement_delivery WHERE transfer_id=$1", transferID).Scan(&state, &failureCode); err != nil {
			t.Fatal(err)
		}
		if state != "FAILED" || failureCode != "RECEIVER_KEY_INVALID" {
			t.Fatalf("invalid key was not terminal: state=%s failure=%s", state, failureCode)
		}
	})
}

func TestHistoricalQRBindingBlocksDirectAndAutomaticDelivery(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	ctx := context.Background()
	source, receiver, transferID := uuid.New(), uuid.New(), uuid.New()
	if err := store.CreateAccount(ctx, source, 500); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, receiver, 0); err != nil {
		t.Fatal(err)
	}
	readyInstruction(t, db, transferID, source, receiver, 100, uuid.New())
	if _, err := store.Settle(ctx, transferID, source, receiver, 100, "historical-qr-delivery", uuid.New()); err != nil {
		t.Fatal(err)
	}
	sourceAccount := uuid.New()
	claimPayload := `{"protocol_version":"p22-qr-v1","transfer_id":"` + transferID.String() + `","idempotency_key":"historical-qr-claim","source_participant_id":"` + source.String() + `","destination_participant_id":"` + receiver.String() + `","source_account_id":"` + uuid.NewString() + `","destination_account_id":"` + uuid.NewString() + `","clearing_account_id":"` + uuid.NewString() + `","amount_minor":100,"currency":"USD","payment_fingerprint":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","correlation_id":"` + uuid.NewString() + `"}`
	if _, err := db.ExecContext(ctx, `INSERT INTO qr_source_binding(transfer_id,idempotency_key,source_participant_id,source_account_id,request_digest,request_payload) VALUES ($1,$2,$3,$4,repeat('a',64),$5::jsonb)`, transferID, "historical-qr-claim", source, sourceAccount, claimPayload); err != nil {
		t.Fatal(err)
	}
	if _, err := store.EnqueueDelivery(ctx, transferID, receiver); err != ErrDeliveryCaptureNotProven {
		t.Fatalf("direct historical QR delivery: expected capture guard, got %v", err)
	}
	if err := store.EnqueueEligibleDeliveries(ctx); err != nil {
		t.Fatal(err)
	}
	var deliveries int
	if err := db.QueryRowContext(ctx, `SELECT count(*) FROM settlement_delivery WHERE transfer_id=$1`, transferID).Scan(&deliveries); err != nil {
		t.Fatal(err)
	}
	var state string
	if err := db.QueryRowContext(ctx, `SELECT state FROM transfer_instruction WHERE transfer_id=$1`, transferID).Scan(&state); err != nil {
		t.Fatal(err)
	}
	if deliveries != 0 || state != "SETTLED" {
		t.Fatalf("historical QR delivery mutated state: deliveries=%d state=%s", deliveries, state)
	}
}

func TestMaterializedQRDeliveryRequiresCaptureProof(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	ctx := context.Background()
	source, receiver, transferID := uuid.New(), uuid.New(), uuid.New()
	if err := store.CreateAccount(ctx, source, 500); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, receiver, 0); err != nil {
		t.Fatal(err)
	}
	readyInstruction(t, db, transferID, source, receiver, 100, uuid.New())
	if _, err := store.Settle(ctx, transferID, source, receiver, 100, "materialized-delivery", uuid.New()); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, `INSERT INTO qr_instruction_link(transfer_id,protocol_version,source_participant_id,source_account_id,payment_fingerprint,claim_digest) VALUES ($1,'p22-qr-v1',$2,$3,repeat('a',64),repeat('b',64))`, transferID, source, uuid.New()); err != nil {
		t.Fatal(err)
	}
	if _, err := store.EnqueueDelivery(ctx, transferID, receiver); err != ErrDeliveryCaptureNotProven {
		t.Fatalf("expected capture proof guard, got %v", err)
	}
	var deliveries int
	if err := db.QueryRowContext(ctx, `SELECT count(*) FROM settlement_delivery WHERE transfer_id=$1`, transferID).Scan(&deliveries); err != nil {
		t.Fatal(err)
	}
	var state string
	if err := db.QueryRowContext(ctx, `SELECT state FROM transfer_instruction WHERE transfer_id=$1`, transferID).Scan(&state); err != nil {
		t.Fatal(err)
	}
	if deliveries != 0 || state != "SETTLED" {
		t.Fatalf("delivery guard mutated state: deliveries=%d state=%s", deliveries, state)
	}
}

func TestDeliveryIsAtLeastOnceAndAcknowledgementIsIdempotent(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	ctx := context.Background()
	source, receiver := uuid.New(), uuid.New()
	transferID := uuid.New()
	if err := store.CreateAccount(ctx, source, 1000); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, receiver, 0); err != nil {
		t.Fatal(err)
	}
	instructions := instruction.NewStore(db)
	if _, err := instructions.Create(ctx, instruction.Instruction{TransferID: transferID, IdempotencyKey: "delivery-instruction", SourceParticipantID: source, DestinationParticipantID: &receiver, AmountMinor: 250, Currency: "USD", CorrelationID: uuid.New()}); err != nil {
		t.Fatal(err)
	}
	for _, state := range []transfer.State{transfer.Validating, transfer.FundsReserved, transfer.ReadyForSettlement} {
		if err := instructions.Advance(ctx, transferID, state, uuid.New()); err != nil {
			t.Fatal(err)
		}
	}
	if _, err := store.Settle(ctx, transferID, source, receiver, 250, "delivery-settlement", uuid.New()); err != nil {
		t.Fatal(err)
	}
	first, err := store.EnqueueDelivery(ctx, transferID, receiver)
	if err != nil {
		t.Fatal(err)
	}
	replay, err := store.EnqueueDelivery(ctx, transferID, receiver)
	if err != nil {
		t.Fatal(err)
	}
	if first.DeliveryID != replay.DeliveryID || first.State != "PENDING" {
		t.Fatalf("repetición de entrega inesperada: %+v %+v", first, replay)
	}
	eventID := first.EventID
	applied, err := store.AcknowledgeDelivery(ctx, first.DeliveryID, receiver, eventID)
	if err != nil {
		t.Fatal(err)
	}
	duplicate, err := store.AcknowledgeDelivery(ctx, first.DeliveryID, receiver, eventID)
	if err != nil {
		t.Fatal(err)
	}
	if applied.State != "APPLIED" || duplicate.State != "APPLIED" {
		t.Fatalf("confirmación inesperada: %+v %+v", applied, duplicate)
	}
	if _, err := store.AcknowledgeDelivery(ctx, first.DeliveryID, receiver, uuid.New()); err != ErrDeliveryConflict {
		t.Fatalf("se esperaba el rechazo del evento conflictivo, se obtuvo %v", err)
	}
	if _, err := instructions.Get(ctx, transferID); err != nil {
		t.Fatal(err)
	}
}

func TestReplayDeliveryPreservesIdentityAttemptsAndIsIdempotent(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	ctx := context.Background()
	source, receiver, transferID := uuid.New(), uuid.New(), uuid.New()
	if err := store.CreateAccount(ctx, source, 1000); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, receiver, 0); err != nil {
		t.Fatal(err)
	}
	instructions := instruction.NewStore(db)
	if _, err := instructions.Create(ctx, instruction.Instruction{TransferID: transferID, IdempotencyKey: "replay-instruction", SourceParticipantID: source, DestinationParticipantID: &receiver, AmountMinor: 250, Currency: "USD", CorrelationID: uuid.New()}); err != nil {
		t.Fatal(err)
	}
	for _, state := range []transfer.State{transfer.Validating, transfer.FundsReserved, transfer.ReadyForSettlement} {
		if err := instructions.Advance(ctx, transferID, state, uuid.New()); err != nil {
			t.Fatal(err)
		}
	}
	if _, err := store.Settle(ctx, transferID, source, receiver, 250, "replay-settlement", uuid.New()); err != nil {
		t.Fatal(err)
	}
	delivery, err := store.EnqueueDelivery(ctx, transferID, receiver)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, `UPDATE settlement_delivery SET state='FAILED',failure_code='DELIVERY_DLQ',failure_detail='outage',attempt_count=5 WHERE delivery_id=$1`, delivery.DeliveryID); err != nil {
		t.Fatal(err)
	}
	replayed, err := store.ReplayDelivery(ctx, delivery.DeliveryID)
	if err != nil {
		t.Fatal(err)
	}
	if replayed.State != "PENDING" || replayed.DeliveryID != delivery.DeliveryID || replayed.EventID != delivery.EventID || replayed.AttemptCount != 5 {
		t.Fatalf("replay alteró el contrato: %+v original=%+v", replayed, delivery)
	}
	repeated, err := store.ReplayDelivery(ctx, delivery.DeliveryID)
	if err != nil {
		t.Fatal(err)
	}
	if repeated.DeliveryID != delivery.DeliveryID || repeated.EventID != delivery.EventID || repeated.AttemptCount != 5 || repeated.State != "PENDING" {
		t.Fatalf("replay no idempotente: %+v", repeated)
	}
	var instructionState string
	if err := db.QueryRowContext(ctx, `SELECT state FROM transfer_instruction WHERE transfer_id=$1`, transferID).Scan(&instructionState); err != nil {
		t.Fatal(err)
	}
	if instructionState != "CREDIT_PENDING" {
		t.Fatalf("estado de transferencia inesperado: %s", instructionState)
	}
}

func TestIndependentDeliveriesApplyInReverseArrivalOrderIdempotently(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	ctx := context.Background()
	source, receiver := uuid.New(), uuid.New()
	if err := store.CreateAccount(ctx, source, 1000); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, receiver, 0); err != nil {
		t.Fatal(err)
	}
	instructions := instruction.NewStore(db)
	transfers := []struct {
		id     uuid.UUID
		amount int64
		key    string
	}{
		{uuid.New(), 300, "reverse-second"},
		{uuid.New(), 200, "reverse-first"},
	}
	for _, item := range transfers {
		if _, err := instructions.Create(ctx, instruction.Instruction{TransferID: item.id, IdempotencyKey: item.key, SourceParticipantID: source, DestinationParticipantID: &receiver, AmountMinor: item.amount, Currency: "USD", CorrelationID: uuid.New()}); err != nil {
			t.Fatal(err)
		}
		for _, state := range []transfer.State{transfer.Validating, transfer.FundsReserved, transfer.ReadyForSettlement} {
			if err := instructions.Advance(ctx, item.id, state, uuid.New()); err != nil {
				t.Fatal(err)
			}
		}
		if _, err := store.Settle(ctx, item.id, source, receiver, item.amount, item.key+"-settlement", uuid.New()); err != nil {
			t.Fatal(err)
		}
	}

	// Apply the independent deliveries in reverse arrival order; no global order is asserted.
	second, err := store.EnqueueDelivery(ctx, transfers[0].id, receiver)
	if err != nil {
		t.Fatal(err)
	}
	first, err := store.EnqueueDelivery(ctx, transfers[1].id, receiver)
	if err != nil {
		t.Fatal(err)
	}
	for _, delivery := range []Delivery{second, first} {
		if _, err := store.AcknowledgeDelivery(ctx, delivery.DeliveryID, receiver, delivery.EventID); err != nil {
			t.Fatal(err)
		}
		if _, err := store.AcknowledgeDelivery(ctx, delivery.DeliveryID, receiver, delivery.EventID); err != nil {
			t.Fatal(err)
		}
	}

	var sourceBalance, receiverBalance int64
	if err := db.QueryRowContext(ctx, "SELECT balance_minor FROM settlement_account WHERE participant_id=$1", source).Scan(&sourceBalance); err != nil {
		t.Fatal(err)
	}
	if err := db.QueryRowContext(ctx, "SELECT balance_minor FROM settlement_account WHERE participant_id=$1", receiver).Scan(&receiverBalance); err != nil {
		t.Fatal(err)
	}
	if sourceBalance != 500 || receiverBalance != 500 {
		t.Fatalf("posiciones inesperadas: %d/%d", sourceBalance, receiverBalance)
	}
	var deliveries, applied, debits, credits int
	if err := db.QueryRowContext(ctx, `SELECT COUNT(*), COUNT(*) FILTER (WHERE state='APPLIED') FROM settlement_delivery`).Scan(&deliveries, &applied); err != nil {
		t.Fatal(err)
	}
	if err := db.QueryRowContext(ctx, `SELECT COUNT(*) FILTER (WHERE direction='DEBIT'), COUNT(*) FILTER (WHERE direction='CREDIT') FROM settlement_entry`).Scan(&debits, &credits); err != nil {
		t.Fatal(err)
	}
	if deliveries != 2 || applied != 2 || debits != 2 || credits != 2 {
		t.Fatalf("evidencia inesperada: deliveries=%d applied=%d debit=%d credit=%d", deliveries, applied, debits, credits)
	}
}

func TestDeliveryRejectsWrongReceiver(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	ctx := context.Background()
	source, receiver, wrong := uuid.New(), uuid.New(), uuid.New()
	transferID := uuid.New()
	if err := store.CreateAccount(ctx, source, 100); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, receiver, 0); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, wrong, 0); err != nil {
		t.Fatal(err)
	}
	instructions := instruction.NewStore(db)
	if _, err := instructions.Create(ctx, instruction.Instruction{TransferID: transferID, IdempotencyKey: "wrong-receiver-instruction", SourceParticipantID: source, DestinationParticipantID: &receiver, AmountMinor: 50, Currency: "USD", CorrelationID: uuid.New()}); err != nil {
		t.Fatal(err)
	}
	for _, state := range []transfer.State{transfer.Validating, transfer.FundsReserved, transfer.ReadyForSettlement} {
		if err := instructions.Advance(ctx, transferID, state, uuid.New()); err != nil {
			t.Fatal(err)
		}
	}
	if _, err := store.Settle(ctx, transferID, source, receiver, 50, "wrong-receiver-settlement", uuid.New()); err != nil {
		t.Fatal(err)
	}
	delivery, err := store.EnqueueDelivery(ctx, transferID, receiver)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := store.AcknowledgeDelivery(ctx, delivery.DeliveryID, wrong, uuid.New()); err != ErrDeliveryConflict {
		t.Fatalf("se esperaba el rechazo del receptor incorrecto, se obtuvo %v", err)
	}
}
