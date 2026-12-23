package directory

import (
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestAuditEndpointsRequireBearerAuthorization(t *testing.T) {
	t.Setenv("DIRECTORY_AUDIT_TOKEN", "audit-token")
	mux := http.NewServeMux()
	NewHandler(nil).Register(mux)
	for _, path := range []string{"/internal/v1/directory/audit", "/internal/v1/directory/audit/export"} {
		req := httptest.NewRequest(http.MethodGet, path, nil)
		res := httptest.NewRecorder()
		mux.ServeHTTP(res, req)
		if res.Code != http.StatusUnauthorized {
			t.Fatalf("%s: expected 401, got %d", path, res.Code)
		}
	}
}

func TestAuditPaginationDefaultsAreBounded(t *testing.T) {
	req := httptest.NewRequest(http.MethodGet, "/internal/v1/directory/audit?offset=-5&limit=999", nil)
	offset, limit := parsePage(req)
	if offset != 0 || limit != 100 {
		t.Fatalf("unexpected page bounds: %d/%d", offset, limit)
	}
}
