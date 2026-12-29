package instruction

import (
	"testing"

	"github.com/google/uuid"
)

func TestResolveQRReceiverClearingAccountRequiresExplicitDestinationMap(t *testing.T) {
	destination := uuid.New()
	clearing := uuid.New()
	t.Setenv("QR_RECEIVER_CLEARING_ACCOUNT_IDS", "")
	if _, err := resolveQRReceiverClearingAccount(destination, uuid.Nil); err == nil {
		t.Fatal("missing receiver clearing configuration was accepted")
	}
	t.Setenv("QR_RECEIVER_CLEARING_ACCOUNT_IDS", `{"`+destination.String()+`":"`+clearing.String()+`"}`)
	if got, err := resolveQRReceiverClearingAccount(destination, uuid.Nil); err != nil || got != clearing {
		t.Fatalf("explicit clearing map not resolved: got=%s err=%v", got, err)
	}
	if _, err := resolveQRReceiverClearingAccount(destination, uuid.New()); err == nil {
		t.Fatal("mismatched caller clearing account was accepted")
	}
}

func TestResolveQRReceiverClearingAccountRejectsMalformedOrUnknownMap(t *testing.T) {
	destination := uuid.New()
	for _, value := range []string{"{}", "not-json", `{"` + uuid.NewString() + `":"` + uuid.NewString() + `"}`} {
		t.Setenv("QR_RECEIVER_CLEARING_ACCOUNT_IDS", value)
		if _, err := resolveQRReceiverClearingAccount(destination, uuid.Nil); err == nil {
			t.Fatalf("invalid receiver clearing map %q was accepted", value)
		}
	}
}
