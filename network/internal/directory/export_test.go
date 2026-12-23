package directory

import (
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestAuditExportRequiresAuthorization(t *testing.T) {
	t.Setenv("DIRECTORY_AUDIT_TOKEN", "operator-token")
	mux := http.NewServeMux()
	NewHandler(nil).Register(mux)
	req := httptest.NewRequest(http.MethodGet, "/internal/v1/directory/audit/export", nil)
	req.Header.Set("Authorization", "Bearer wrong")
	res := httptest.NewRecorder()
	mux.ServeHTTP(res, req)
	if res.Code != http.StatusUnauthorized {
		t.Fatalf("expected 401, got %d", res.Code)
	}
}
