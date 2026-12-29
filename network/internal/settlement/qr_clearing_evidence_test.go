package settlement

import (
	"context"
	"encoding/json"
	"testing"

	"github.com/cholopay/network/internal/instruction"
	"github.com/google/uuid"
)

func TestQRSettlementEvidenceUsesNormalizedClaimClearing(t *testing.T) {
	db, store := testStore(t)
	defer db.Close()
	ctx := context.Background()
	source, destination := uuid.New(), uuid.New()
	sourceAccount, destinationAccount, clearing := uuid.New(), uuid.New(), uuid.New()
	transferID, correlation := uuid.New(), uuid.New()
	fingerprint := "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
	if err := store.CreateAccount(ctx, source, 500); err != nil {
		t.Fatal(err)
	}
	if err := store.CreateAccount(ctx, destination, 0); err != nil {
		t.Fatal(err)
	}
	readyInstruction(t, db, transferID, source, destination, 125, correlation, destinationAccount, clearing)

	claim := map[string]any{
		"protocol_version": "p22-qr-v1", "transfer_id": transferID, "idempotency_key": "evidence-" + uuid.NewString(),
		"source_participant_id": source, "destination_participant_id": destination,
		"source_account_id": sourceAccount, "destination_account_id": destinationAccount,
		"clearing_account_id": clearing, "amount_minor": 125, "currency": "USD",
		"payment_fingerprint": fingerprint, "correlation_id": correlation,
		"qr_kind": "STATIC", "qr_payload_hash": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
		"qr_key_id": uuid.New(),
	}
	payload, err := json.Marshal(claim)
	if err != nil {
		t.Fatal(err)
	}
	claimDigest, err := instruction.QRBindingDigestFromJSON(payload)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, `INSERT INTO qr_source_binding (transfer_id,idempotency_key,source_participant_id,source_account_id,request_digest,request_payload) VALUES ($1,$2,$3,$4,$5,$6::jsonb)`, transferID, claim["idempotency_key"], source, sourceAccount, claimDigest, string(payload)); err != nil {
		t.Fatal(err)
	}
	if _, err := db.ExecContext(ctx, `INSERT INTO qr_instruction_link (transfer_id,protocol_version,source_participant_id,source_account_id,payment_fingerprint,claim_digest) VALUES ($1,'p22-qr-v1',$2,$3,$4,$5)`, transferID, source, sourceAccount, fingerprint, claimDigest); err != nil {
		t.Fatal(err)
	}
	journalID := uuid.New()
	if _, err := db.ExecContext(ctx, `INSERT INTO settlement_journal (journal_id,transfer_id,idempotency_key,request_hash,source_participant_id,destination_participant_id,destination_account_id,clearing_account_id,amount_minor,currency,correlation_id,qr_source_account_id,qr_payment_fingerprint) VALUES ($1,$2,$3,repeat('b',64),$4,$5,$6,$7,125,'USD',$8,$9,$10)`, journalID, transferID, "evidence-settle-"+uuid.NewString(), source, destination, destinationAccount, clearing, correlation, sourceAccount, fingerprint); err != nil {
		t.Fatal(err)
	}

	evidence, err := store.QRSettlementEvidence(ctx, transferID, source)
	if err != nil {
		t.Fatal(err)
	}
	if evidence.State != "SETTLED_JOURNAL_COMMITTED" || evidence.ClearingAccountID != clearing.String() || evidence.ClaimDigest != claimDigest {
		t.Fatalf("evidence did not match normalized claim: state=%s clearing=%s digest=%s", evidence.State, evidence.ClearingAccountID, evidence.ClaimDigest)
	}
}
