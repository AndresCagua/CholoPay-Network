package orchestration

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/google/uuid"
)

func TestOrchestrationHMACKeyOverlapAndRetirement(t *testing.T) {
	const body = `{}` // The authorized transport reaches ordinary request validation; it never writes state.
	keyFile := filepath.Join(t.TempDir(), "signing.json")
	mux := http.NewServeMux()
	NewHandlerWithHMACKeyFile(nil, "legacy-synthetic", keyFile).Register(mux)
	writeRing := func(contents string) {
		t.Helper()
		if err := os.WriteFile(keyFile, []byte(contents), 0600); err != nil {
			t.Fatal(err)
		}
	}
	assertStatus := func(key string, want int) {
		t.Helper()
		timestamp := strconv.FormatInt(time.Now().Unix(), 10)
		requestID := uuid.NewString()
		mac := hmac.New(sha256.New, []byte(key))
		_, _ = mac.Write([]byte(timestamp + "." + requestID + "." + body))
		req := httptest.NewRequest(http.MethodPost, "/internal/v1/inter-network/transfers", strings.NewReader(body))
		req.Header.Set("X-CholoPay-Timestamp", timestamp)
		req.Header.Set("X-CholoPay-Request-Id", requestID)
		req.Header.Set("X-CholoPay-Signature", hex.EncodeToString(mac.Sum(nil)))
		response := httptest.NewRecorder()
		mux.ServeHTTP(response, req)
		if response.Code != want {
			t.Fatalf("got HTTP %d, want %d", response.Code, want)
		}
	}
	writeRing(`{"active":"new-synthetic","previous":"old-synthetic"}`)
	assertStatus("old-synthetic", http.StatusBadRequest)
	assertStatus("new-synthetic", http.StatusBadRequest)
	assertStatus("legacy-synthetic", http.StatusUnauthorized)
	writeRing(`{"active":"new-synthetic"}`)
	assertStatus("old-synthetic", http.StatusUnauthorized)
	assertStatus("new-synthetic", http.StatusBadRequest)
	writeRing(`{}`)
	assertStatus("legacy-synthetic", http.StatusUnauthorized)
}
