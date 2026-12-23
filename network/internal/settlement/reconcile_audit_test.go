package settlement

import (
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestReconciliationAuditRoutesRequireOperatorBearer(t *testing.T) {
	t.Setenv("OPERATOR_CONSOLE_TOKEN", "operator-token")
	mux := http.NewServeMux()
	NewReconciliationHandler(nil).Register(mux)
	for _, path := range []string{"/internal/v1/reconciliation/runs", "/internal/v1/reconciliation/export"} {
		req := httptest.NewRequest(http.MethodGet, path, nil)
		res := httptest.NewRecorder()
		mux.ServeHTTP(res, req)
		if res.Code != http.StatusUnauthorized {
			t.Fatalf("%s: expected 401, got %d", path, res.Code)
		}
	}
}
