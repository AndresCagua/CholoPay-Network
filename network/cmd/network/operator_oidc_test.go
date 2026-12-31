package main

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/cholopay/network/internal/routing"
)

func TestOperatorSessionRequiresVerifiedOperatorRole(t *testing.T) {
	for _, roles := range [][]string{nil, {"READ_ONLY"}, {"SETTLEMENT_OPERATOR"}} {
		if operatorRoleAllowed(roles) {
			t.Fatalf("roles %v must not authorize operator session", roles)
		}
	}
	if !operatorRoleAllowed([]string{"operator"}) {
		t.Fatal("explicit operator role should authorize operator session")
	}
}

type staticOperatorVerifier struct {
	token *operatorVerifiedToken
	err   error
}

func (v staticOperatorVerifier) Verify(context.Context, string) (*operatorVerifiedToken, error) { return v.token, v.err }

func TestOperatorOIDCSessionRejectsRoleBearingIDToken(t *testing.T) {
	token := &operatorVerifiedToken{Subject: "subject-1", Roles: []string{"operator"}, TokenUse: "id", Expiry: time.Now().Add(time.Hour)}
	request := httptest.NewRequest("GET", "/oidc/v1/operator/session", nil)
	request.Header.Set("Authorization", "Bearer signed")
	response := httptest.NewRecorder()
	operatorOIDCSessionHandler(staticOperatorVerifier{token: token}).ServeHTTP(response, request)
	if response.Code != 401 {
		t.Fatalf("role-bearing ID token must be rejected, got %d", response.Code)
	}
}

func TestOperatorOIDCSessionRequiresExplicitOperatorRole(t *testing.T) {
	for _, roles := range [][]string{nil, {"READ_ONLY"}, {"SETTLEMENT_OPERATOR"}} {
		token := &operatorVerifiedToken{Subject: "subject-1", Roles: roles, TokenUse: "access", Expiry: time.Now().Add(time.Hour)}
		request := httptest.NewRequest("GET", "/oidc/v1/operator/session", nil)
		request.Header.Set("Authorization", "Bearer signed")
		response := httptest.NewRecorder()
		operatorOIDCSessionHandler(staticOperatorVerifier{token: token}).ServeHTTP(response, request)
		if response.Code != 403 {
			t.Fatalf("roles %v: expected 403, got %d", roles, response.Code)
		}
	}
	token := &operatorVerifiedToken{Subject: "subject-1", Roles: []string{"operator"}, TokenUse: "access", Expiry: time.Now().Add(time.Hour)}
	request := httptest.NewRequest("GET", "/oidc/v1/operator/session", nil)
	request.Header.Set("Authorization", "Bearer signed")
	response := httptest.NewRecorder()
	operatorOIDCSessionHandler(staticOperatorVerifier{token: token}).ServeHTTP(response, request)
	if response.Code != 200 || !strings.Contains(response.Body.String(), `"subject":"subject-1"`) {
		t.Fatalf("expected authenticated operator session, got %d: %s", response.Code, response.Body)
	}
}

func TestNewOperatorOIDCVerifierAcceptsInternalJWKSWithoutIssuerDiscovery(t *testing.T) {
	verifier, err := newOperatorOIDCVerifier(context.Background(), "https://public.example/realm", "operator-api", "http://keycloak:8080/realm/keys")
	if err != nil || verifier == nil {
		t.Fatalf("expected direct internal JWKS verifier, got %v", err)
	}
}

func TestOperatorOIDCVerifierRejectsInvalidJWKSURL(t *testing.T) {
	if _, err := newOperatorOIDCVerifier(context.Background(), "https://public.example/realm", "operator-api", "file:///etc/passwd"); err == nil {
		t.Fatal("non-HTTP JWKS URL must be rejected")
	}
}

func TestOperatorOIDCHTTPClientBoundsRequestsAndRefusesRedirects(t *testing.T) {
	if operatorOIDCHTTPClient().Timeout <= 0 {
		t.Fatal("OIDC HTTP client must have a bounded timeout")
	}
	followed := false
	target := httptest.NewServer(http.HandlerFunc(func(http.ResponseWriter, *http.Request) { followed = true }))
	defer target.Close()
	redirect := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		http.Redirect(w, &http.Request{}, target.URL, http.StatusFound)
	}))
	defer redirect.Close()
	response, err := operatorOIDCHTTPClient().Get(redirect.URL)
	if err != nil {
		t.Fatal(err)
	}
	response.Body.Close()
	if response.StatusCode != http.StatusFound || followed {
		t.Fatalf("redirect must not be followed: status=%d followed=%v", response.StatusCode, followed)
	}
}

func TestOperatorOIDCSessionValidatesSignedTokensAndSeparatesLegacyRouter(t *testing.T) {
	fixtures := newSignedOperatorTestTokens(t)
	verifier, err := newOperatorOIDCVerifier(context.Background(), fixtures.issuer, "operator-api", fixtures.jwksURL)
	if err != nil {
		t.Fatal(err)
	}
	handler := operatorOIDCSessionHandler(verifier)
	callSession := func(token string) *httptest.ResponseRecorder {
		t.Helper()
		request := httptest.NewRequest(http.MethodGet, "/oidc/v1/operator/session", nil)
		request.Header.Set("Authorization", "Bearer "+token)
		response := httptest.NewRecorder()
		handler.ServeHTTP(response, request)
		return response
	}

	valid := fixtures.mint("operator-api", "access", time.Now().Add(time.Hour), []string{"operator"})
	if response := callSession(valid); response.Code != http.StatusOK {
		t.Fatalf("valid signed operator access token: got %d: %s", response.Code, response.Body)
	}
	if response := callSession(fixtures.mint("operator-api", "access", time.Now().Add(-time.Minute), []string{"operator"})); response.Code != http.StatusUnauthorized {
		t.Fatalf("expired signed access token: got %d, want 401", response.Code)
	}
	if response := callSession(fixtures.mint("bank-api", "access", time.Now().Add(time.Hour), []string{"operator"})); response.Code != http.StatusUnauthorized {
		t.Fatalf("wallet-audience access token: got %d, want 401", response.Code)
	}
	if response := callSession(fixtures.mint("operator-api", "id", time.Now().Add(time.Hour), []string{"operator"})); response.Code != http.StatusUnauthorized {
		t.Fatalf("role-bearing ID token: got %d, want 401", response.Code)
	}
	if response := callSession(fixtures.mint("operator-api", "access", time.Now().Add(time.Hour), []string{"AUDITOR"})); response.Code != http.StatusForbidden {
		t.Fatalf("operator access token without operator role: got %d, want 403", response.Code)
	}

	legacyMux := http.NewServeMux()
	routing.NewOperatorHandler(nil, "legacy-machine-secret").Register(legacyMux)
	legacyRequest := httptest.NewRequest(http.MethodGet, "/internal/v1/operator/networks", nil)
	legacyRequest.Header.Set("Authorization", "Bearer "+valid)
	legacyResponse := httptest.NewRecorder()
	legacyMux.ServeHTTP(legacyResponse, legacyRequest)
	if legacyResponse.Code != http.StatusUnauthorized {
		t.Fatalf("OIDC token must not authorize legacy machine route: got %d, want 401", legacyResponse.Code)
	}
}

func TestOperatorOIDCSessionFailsClosedWithoutBearer(t *testing.T) {
	handler := operatorOIDCSessionHandler(nil)
	response := httptest.NewRecorder()
	handler.ServeHTTP(response, httptest.NewRequest("GET", "/oidc/v1/operator/session", nil))
	if response.Code != 401 {
		t.Fatalf("expected 401 without bearer, got %d", response.Code)
	}
}
