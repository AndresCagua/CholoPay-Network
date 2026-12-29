package instruction

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"testing"

	"github.com/google/uuid"
)

func TestQRBindingDigestMatchesCurrentAndLegacyClaims(t *testing.T) {
	claim := qrBindingRequest{
		ProtocolVersion:          "p22-qr-v1",
		TransferID:               uuid.New(),
		IdempotencyKey:           "legacy-digest-test",
		SourceParticipantID:      uuid.New(),
		DestinationParticipantID: uuid.New(),
		SourceAccountID:          uuid.New(),
		DestinationAccountID:     uuid.New(),
		ClearingAccountID:        uuid.New(),
		AmountMinor:              125,
		Currency:                 "USD",
		PaymentFingerprint:       "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
		CorrelationID:            uuid.New(),
	}
	payload, err := json.Marshal(claim)
	if err != nil {
		t.Fatal(err)
	}
	current := qrBindingDigest(claim)
	legacyBytes, err := json.Marshal(claim)
	if err != nil {
		t.Fatal(err)
	}
	legacyDigest := sha256.Sum256(legacyBytes)
	legacy := hex.EncodeToString(legacyDigest[:])
	for name, digest := range map[string]string{"current": current, "legacy": legacy} {
		t.Run(name, func(t *testing.T) {
			matched, err := QRBindingDigestMatches(payload, digest)
			if err != nil || !matched {
				t.Fatalf("digest %s did not match: matched=%v err=%v", name, matched, err)
			}
		})
	}
}
