package directory

import (
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestAuditPaginationParsesSafeDefaults(t *testing.T) {
	cases := map[string][2]int{"": {0, 100}, "?offset=4&limit=20": {4, 20}, "?offset=-1&limit=500": {0, 100}}
	for raw, expected := range cases {
		req := httptest.NewRequest(http.MethodGet, "/internal/v1/directory/audit"+raw, nil)
		offset, limit := parsePage(req)
		if offset != expected[0] || limit != expected[1] {
			t.Fatalf("%s: got %d/%d", raw, offset, limit)
		}
	}
}
