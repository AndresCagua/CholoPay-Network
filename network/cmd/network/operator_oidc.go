package main

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/url"
	"strings"
	"time"

	"github.com/coreos/go-oidc/v3/oidc"
)

const operatorRole = "operator"
const operatorOIDCHTTPTimeout = 5 * time.Second

type operatorVerifiedToken struct {
	Subject  string
	Roles    []string
	TokenUse string
	Expiry   time.Time
}

type operatorTokenVerifier interface {
	Verify(context.Context, string) (*operatorVerifiedToken, error)
}

type verifiedOIDCToken struct { verifier *oidc.IDTokenVerifier }

func (v verifiedOIDCToken) Verify(ctx context.Context, raw string) (*operatorVerifiedToken, error) {
	token, err := v.verifier.Verify(ctx, raw)
	if err != nil { return nil, err }
	var claims struct {
		Subject string `json:"sub"`
		RealmAccess struct { Roles []string `json:"roles"` } `json:"realm_access"`
		TokenUse string `json:"token_use"`
	}
	if err := token.Claims(&claims); err != nil { return nil, err }
	return &operatorVerifiedToken{Subject: claims.Subject, Roles: claims.RealmAccess.Roles, TokenUse: claims.TokenUse, Expiry: token.Expiry}, nil
}

type operatorSession struct {
	Subject   string   `json:"subject"`
	Roles     []string `json:"roles"`
	ExpiresAt int64    `json:"expires_at"`
}

func operatorRoleAllowed(roles []string) bool {
	for _, role := range roles {
		if role == operatorRole {
			return true
		}
	}
	return false
}

func operatorOIDCSessionHandler(verifier operatorTokenVerifier) http.HandlerFunc {
	return operatorOIDCSessionHandlerWithOrigin(verifier, "")
}

func operatorOIDCSessionHandlerWithOrigin(verifier operatorTokenVerifier, webOrigin string) http.HandlerFunc {
	if webOrigin == "" {
		webOrigin = "http://localhost:3004"
	}
	return func(w http.ResponseWriter, r *http.Request) {
		if origin := r.Header.Get("Origin"); origin != "" {
			if origin != webOrigin {
				http.Error(w, "origen no permitido", http.StatusForbidden)
				return
			}
			w.Header().Set("Access-Control-Allow-Origin", origin)
			w.Header().Set("Vary", "Origin")
			w.Header().Set("Access-Control-Allow-Headers", "Authorization, Accept")
			w.Header().Set("Access-Control-Allow-Methods", "GET, OPTIONS")
		}
		if r.Method == http.MethodOptions {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		if r.Method != http.MethodGet {
			http.Error(w, "método no permitido", http.StatusMethodNotAllowed)
			return
		}
		value := r.Header.Get("Authorization")
		if !strings.HasPrefix(value, "Bearer ") || strings.TrimSpace(strings.TrimPrefix(value, "Bearer ")) == "" || strings.ContainsAny(strings.TrimPrefix(value, "Bearer "), " \t\r\n") {
			http.Error(w, "se requiere una sesión de operador", http.StatusUnauthorized)
			return
		}
		if verifier == nil {
			http.Error(w, "la autenticación del operador no está disponible", http.StatusServiceUnavailable)
			return
		}
		token, err := verifier.Verify(r.Context(), strings.TrimPrefix(value, "Bearer "))
		if err != nil {
			http.Error(w, "sesión de operador inválida o vencida", http.StatusUnauthorized)
			return
		}
		if token.TokenUse != "access" {
			http.Error(w, "se requiere un token de acceso", http.StatusUnauthorized)
			return
		}
		if token.Subject == "" || !operatorRoleAllowed(token.Roles) {
			http.Error(w, "la identidad no tiene el rol de operador requerido", http.StatusForbidden)
			return
		}
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(operatorSession{Subject: token.Subject, Roles: []string{operatorRole}, ExpiresAt: token.Expiry.Unix()})
	}
}

func operatorOIDCHTTPClient() *http.Client {
	return &http.Client{
		Timeout: operatorOIDCHTTPTimeout,
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
	}
}

func newOperatorOIDCVerifier(ctx context.Context, issuer, audience, jwksURL string) (operatorTokenVerifier, error) {
	if issuer == "" || audience == "" {
		return nil, errors.New("OIDC_OPERATOR_ISSUER y OIDC_OPERATOR_AUDIENCE son obligatorios")
	}
	client := operatorOIDCHTTPClient()
	ctx = oidc.ClientContext(ctx, client)
	config := &oidc.Config{ClientID: audience, Now: time.Now}
	if jwksURL != "" {
		parsed, err := url.ParseRequestURI(jwksURL)
		if err != nil || (parsed.Scheme != "http" && parsed.Scheme != "https") || parsed.Host == "" || parsed.User != nil || parsed.Fragment != "" {
			return nil, errors.New("OIDC_OPERATOR_JWKS_URL debe ser una URL HTTP(S) absoluta válida")
		}
		keySet := oidc.NewRemoteKeySet(ctx, jwksURL)
		return verifiedOIDCToken{verifier: oidc.NewVerifier(issuer, keySet, config)}, nil
	}
	provider, err := oidc.NewProvider(ctx, issuer)
	if err != nil {
		return nil, err
	}
	return verifiedOIDCToken{verifier: provider.Verifier(config)}, nil
}
