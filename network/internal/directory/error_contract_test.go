package directory

import (
	"encoding/json"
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
	var body map[string]string
	if err := json.NewDecoder(w.Body).Decode(&body); err != nil || body["error"] == "" || body["message"] == "" {
		t.Fatalf("invalid error contract: %v", err)
	}
}
