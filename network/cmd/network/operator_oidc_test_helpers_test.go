package main

import (
	"crypto/rand"
	"crypto/rsa"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	jose "github.com/go-jose/go-jose/v4"
	"github.com/go-jose/go-jose/v4/jwt"
)

type signedOperatorTestTokens struct {
	issuer   string
	jwksURL  string
	mint     func(audience, tokenUse string, expiry time.Time, roles []string) string
}

func newSignedOperatorTestTokens(t *testing.T) signedOperatorTestTokens {
	t.Helper()
	key, err := rsa.GenerateKey(rand.Reader, 2048)
	if err != nil {
		t.Fatal(err)
	}
	public := jose.JSONWebKey{Key: &key.PublicKey, KeyID: "operator-test-key", Use: "sig", Algorithm: string(jose.RS256)}
	jwks, err := json.Marshal(jose.JSONWebKeySet{Keys: []jose.JSONWebKey{public}})
	if err != nil {
		t.Fatal(err)
	}
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/jwks" {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write(jwks)
	}))
	t.Cleanup(server.Close)
	issuer := "https://public.example.test/realms/cholopay-local"
	return signedOperatorTestTokens{
		issuer:  issuer,
		jwksURL: server.URL + "/jwks",
		mint: func(audience, tokenUse string, expiry time.Time, roles []string) string {
			t.Helper()
			signer, signErr := jose.NewSigner(jose.SigningKey{Algorithm: jose.RS256, Key: key}, (&jose.SignerOptions{}).WithType("JWT").WithHeader(jose.HeaderKey("kid"), "operator-test-key"))
			if signErr != nil {
				t.Fatal(signErr)
			}
			raw, serializeErr := jwt.Signed(signer).Claims(map[string]any{
				"iss": issuer,
				"sub": "operator-test-subject",
				"aud": audience,
				"iat": time.Now().Add(-time.Minute).Unix(),
				"exp": expiry.Unix(),
				"token_use": tokenUse,
				"realm_access": map[string]any{"roles": roles},
			}).Serialize()
			if serializeErr != nil {
				t.Fatal(serializeErr)
			}
			return raw
		},
	}
}
