package settlement

import (
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestSettlementEvidenceRejectsUnauthenticatedRequests(t *testing.T) {
	mux := http.NewServeMux()
	NewHandler(nil).Register(mux)
	for _, authorization := range []string{"", "Bearer invalid", "Basic invalid"} {
		t.Run(authorization, func(t *testing.T) {
			req := httptest.NewRequest(http.MethodGet, "/internal/v1/settlements/00000000-0000-4000-8000-000000000001/evidence", nil)
			req.Header.Set("Authorization", authorization)
			response := httptest.NewRecorder()
			mux.ServeHTTP(response, req)
			if response.Code != http.StatusUnauthorized {
				t.Fatalf("unauthenticated evidence request: expected 401, got %d", response.Code)
			}
		})
	}
}
