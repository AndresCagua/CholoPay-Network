package directory

import (
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestDirectoryErrorContractIsJSON(t *testing.T) {
	w := httptest.NewRecorder()
	writeDirectoryError(w, http.StatusUnauthorized, "no autorizado")
	if w.Header().Get("Content-Type") != "application/json" || w.Code != http.StatusUnauthorized {
		t.Fatalf("unexpected error response")
	}
}
