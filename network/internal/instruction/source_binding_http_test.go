package instruction

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestUnsupportedSourceBindingIsRejected(t *testing.T) {
	mux := http.NewServeMux()
	NewHandler(nil).Register(mux)
	for _, fields := range []string{
		`"protocol_version":"p22-qr-v1","source_account_id":"00000000-0000-4000-8000-000000000003",`,
		`"source_account_id":"00000000-0000-4000-8000-000000000003",`,
		`"payment_fingerprint":"example",`,
		`"source_account_id":null,`,
	} {
		t.Run(fields, func(t *testing.T) {
			body := `{` + fields + `"transfer_id":"00000000-0000-4000-8000-000000000001","idempotency_key":"test-key","source_participant_id":"00000000-0000-4000-8000-000000000002","amount_minor":100,"currency":"USD"}`
			for _, authorization := range []string{"", "Bearer arbitrary"} {
				req := httptest.NewRequest(http.MethodPost, "/internal/v1/transfers", strings.NewReader(body))
				req.Header.Set("Authorization", authorization)
				response := httptest.NewRecorder()
				mux.ServeHTTP(response, req)
				if response.Code != http.StatusUnauthorized {
					t.Fatalf("unsupported source binding: expected 401, got %d", response.Code)
				}
			}
		})
	}
}
