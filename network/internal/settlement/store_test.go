package settlement

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"github.com/cholopay/network/internal/instruction"
	"github.com/cholopay/network/internal/routing"
	"github.com/google/uuid"
	_ "github.com/jackc/pgx/v5/stdlib"
	"os"
	"sync"
	"testing"
	"time"
)

func testStore(t *testing.T) (*sql.DB, *Store) {
	t.Helper()
	url := os.Getenv("NETWORK_DB_URL")
	if url == "" {
		t.Skip("NETWORK_DB_URL es necesario para la prueba de integración de Docker")
	}
	db, err := sql.Open("pgx", url)
	if err != nil {
		t.Fatal(err)
	}
	ctx := context.Background()
	if err := db.PingContext(ctx); err != nil {
		t.Fatal(err)
	}
	if err := instruction.Migrate(ctx, db); err != nil {
		t.Fatal(err)
	}
	if err := Migrate(ctx, db); err != nil {
		t.Fatal(err)
	}
	if err := routing.NewStore(db).Migrate(ctx); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, "TRUNCATE reconciliation_difference, reconciliation_run, settlement_delivery, settlement_entry, settlement_journal, settlement_account, qr_instruction_link, qr_source_binding, transfer_instruction CASCADE"); err != nil {
		t.Fatal(err)
	}
	return db, NewStore(db)
}

func readyInstruction(t *testing.T, db *sql.DB, transferID, source, destination uuid.UUID, amount int64, correlation uuid.UUID, deliveryAccounts ...uuid.UUID) {
	t.Helper()
	var destinationAccount, clearingAccount any
	if len(deliveryAccounts) == 2 {
		destinationAccount, clearingAccount = deliveryAccounts[0], deliveryAccounts[1]
	}
	_, err := db.ExecContext(context.Background(), `INSERT INTO transfer_instruction (transfer_id,idempotency_key,request_hash,source_participant_id,destination_participant_id,destination_account_id,clearing_account_id,amount_minor,currency,state,schema_version,correlation_id) VALUES ($1,$2,$3,$4,$5,$6,$7,$8,'USD','READY_FOR_SETTLEMENT',1,$9)`, transferID, "test-"+transferID.String(), instruction.RequestHashWithAccounts(source, &destination, deliveryUUID(deliveryAccounts, 0), deliveryUUID(deliveryAccounts, 1), amount, "USD"), source, destination, destinationAccount, clearingAccount, amount, correlation)
	if err != nil {
		t.Fatal(err)
	}
}

func deliveryUUID(values []uuid.UUID, index int) *uuid.UUID {
	if len(values) != 2 {
		return nil
	}
	value := values[index]
	return &value
}

func TestMaterializedQRLinkIsVerifiedAndCopiedToJournal(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	ctx := context.Background()
	source, destination := uuid.New(), uuid.New()
	destinationAccount, clearingAccount, transferID, correlationID, sourceAccount := uuid.New(), uuid.New(), uuid.New(), uuid.New(), uuid.New()
	qrPayloadID, qrKeyID := uuid.New(), uuid.New()
	qrExpiresAt := time.Date(2099, 1, 2, 3, 4, 5, 6, time.UTC)
	routingStore := routing.NewStore(db)
	networkID := uuid.New()
	if err := routingStore.RegisterNetwork(ctx, routing.Network{ID: networkID, Code: "qr-link-" + networkID.String(), Kind: "BANKING"}); err != nil {
		t.Fatal(err)
	}
	for _, participantID := range []uuid.UUID{source, destination} {
		if err := routingStore.RegisterParticipant(ctx, routing.Participant{ID: participantID, NetworkID: networkID, Code: "qr-link-" + participantID.String()}); err != nil {
			t.Fatal(err)
		}
	}
	if err := store.CreateAccount(ctx, source, 500); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, destination, 0); err != nil {
		t.Fatal(err)
	}
	readyInstruction(t, db, transferID, source, destination, 125, correlationID, destinationAccount, clearingAccount)
	claim := struct {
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
		QRKind                   string     `json:"qr_kind,omitempty"`
		QRPayloadHash            string     `json:"qr_payload_hash,omitempty"`
		QRPayloadID              *uuid.UUID `json:"qr_payload_id,omitempty"`
		QRKeyID                  *uuid.UUID `json:"qr_key_id,omitempty"`
		QRExpiresAt              *time.Time `json:"qr_expires_at,omitempty"`
		QRReference              string     `json:"qr_reference,omitempty"`
	}{"p22-qr-v1", transferID, "materialized-" + uuid.NewString(), source, destination, sourceAccount, destinationAccount, clearingAccount, 125, "USD", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", correlationID, "DYNAMIC", "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", &qrPayloadID, &qrKeyID, &qrExpiresAt, "qr-settlement-reference"}
	payload, err := json.Marshal(claim)
	if err != nil {
		t.Fatal(err)
	}
	claimDigest, err := instruction.QRBindingDigestFromJSON(payload)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, `INSERT INTO qr_source_binding (transfer_id,idempotency_key,source_participant_id,source_account_id,request_digest,request_payload) VALUES ($1,$2,$3,$4,$5,$6::jsonb)`, transferID, claim.IdempotencyKey, source, sourceAccount, claimDigest, string(payload)); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, `INSERT INTO qr_instruction_link (transfer_id,protocol_version,source_participant_id,source_account_id,payment_fingerprint,claim_digest) VALUES ($1,$2,$3,$4,$5,$6)`, transferID, claim.ProtocolVersion, source, sourceAccount, claim.PaymentFingerprint, claimDigest); err != nil {
		t.Fatal(err)
	}
	processed, err := store.SettleReadyOnce(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if !processed {
		t.Fatal("ready QR instruction was not processed")
	}
	var journalID uuid.UUID
	if err := db.QueryRowContext(ctx, `SELECT journal_id FROM settlement_journal WHERE transfer_id=$1`, transferID).Scan(&journalID); err != nil {
		t.Fatal(err)
	}
	var linkedAccount, linkedFingerprint string
	if err := db.QueryRowContext(ctx, `SELECT qr_source_account_id::text,qr_payment_fingerprint FROM settlement_journal WHERE journal_id=$1`, journalID).Scan(&linkedAccount, &linkedFingerprint); err != nil {
		t.Fatal(err)
	}
	if linkedAccount != sourceAccount.String() || linkedFingerprint != claim.PaymentFingerprint {
		t.Fatalf("journal lost QR identity: account=%s fingerprint=%s", linkedAccount, linkedFingerprint)
	}
	settlementKey := "settlement:test-" + transferID.String()
	if _, err := store.Settle(ctx, transferID, source, destination, 125, settlementKey, uuid.New(), destinationAccount, clearingAccount); !errors.Is(err, ErrIdempotencyConflict) {
		t.Fatalf("materialized QR correlation conflict: got %v", err)
	}
}

func TestSettlementIsBalancedAndIdempotent(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	ctx := context.Background()
	source, destination := uuid.New(), uuid.New()
	if err := store.CreateAccount(ctx, source, 1000); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, destination, 0); err != nil {
		t.Fatal(err)
	}
	transferID, correlation := uuid.New(), uuid.New()
	destinationAccount, clearingAccount := uuid.New(), uuid.New()
	readyInstruction(t, db, transferID, source, destination, 250, correlation, destinationAccount, clearingAccount)
	first, err := store.Settle(ctx, transferID, source, destination, 250, "settle-key", correlation, destinationAccount, clearingAccount)
	if err != nil {
		t.Fatal(err)
	}
	legacyHash := instruction.RequestHash(source, &destination, 250, "USD")
	if _, err := db.ExecContext(ctx, `UPDATE settlement_journal SET request_hash=$1 WHERE transfer_id=$2`, legacyHash, transferID); err != nil {
		t.Fatal(err)
	}
	second, err := store.Settle(ctx, uuid.New(), source, destination, 250, "settle-key", uuid.New(), destinationAccount, clearingAccount)
	if err != nil {
		t.Fatal(err)
	}
	if first.TransferID != second.TransferID || !first.Balanced() {
		t.Fatalf("diarios inesperados: %+v %+v", first, second)
	}
	if _, err := store.Settle(ctx, uuid.New(), source, destination, 250, "settle-key", uuid.New(), uuid.New(), clearingAccount); err != ErrIdempotencyConflict {
		t.Fatalf("se esperaba conflicto por binding de cuenta, se obtuvo %v", err)
	}
	var sourceBalance, destinationBalance int64
	if err := db.QueryRowContext(ctx, "SELECT balance_minor FROM settlement_account WHERE participant_id=$1", source).Scan(&sourceBalance); err != nil {
		t.Fatal(err)
	}
	if err := db.QueryRowContext(ctx, "SELECT balance_minor FROM settlement_account WHERE participant_id=$1", destination).Scan(&destinationBalance); err != nil {
		t.Fatal(err)
	}
	if sourceBalance != 750 || destinationBalance != 250 {
		t.Fatalf("posiciones inesperadas: %d/%d", sourceBalance, destinationBalance)
	}
}

func TestConcurrentSettlementsCannotOverdraw(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	ctx := context.Background()
	source, destination := uuid.New(), uuid.New()
	if err := store.CreateAccount(ctx, source, 1000); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, destination, 0); err != nil {
		t.Fatal(err)
	}
	var wg sync.WaitGroup
	var mu sync.Mutex
	successful := 0
	for i := 0; i < 20; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			transferID, correlation := uuid.New(), uuid.New()
			readyInstruction(t, db, transferID, source, destination, 100, correlation)
			_, err := store.Settle(ctx, transferID, source, destination, 100, "concurrent-"+uuid.NewString(), correlation)
			if err == nil {
				mu.Lock()
				successful++
				mu.Unlock()
			}
		}(i)
	}
	wg.Wait()
	if successful != 10 {
		t.Fatalf("se esperaban 10 liquidaciones exitosas, se obtuvieron %d", successful)
	}
	var sourceBalance, destinationBalance int64
	if err := db.QueryRowContext(ctx, "SELECT balance_minor FROM settlement_account WHERE participant_id=$1", source).Scan(&sourceBalance); err != nil {
		t.Fatal(err)
	}
	if err := db.QueryRowContext(ctx, "SELECT balance_minor FROM settlement_account WHERE participant_id=$1", destination).Scan(&destinationBalance); err != nil {
		t.Fatal(err)
	}
	if sourceBalance < 0 || sourceBalance+destinationBalance != 1000 {
		t.Fatalf("conservation failure: %d/%d", sourceBalance, destinationBalance)
	}
}
