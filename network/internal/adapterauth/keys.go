package adapterauth

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"strings"
)

// KeySet contains the current signing key and keys accepted during overlap.
type KeySet struct {
	Active   []byte
	Previous [][]byte
}

const maxKeyFileBytes = 16 * 1024

// Load reads the file on every call. An empty path preserves the configured
// legacy secret; a configured file is authoritative and never falls back.
func Load(path, legacySecret string) (KeySet, error) {
	if path == "" {
		if legacySecret == "" {
			return KeySet{}, errors.New("HMAC key is not configured")
		}
		return KeySet{Active: []byte(legacySecret)}, nil
	}
	file, err := os.Open(path)
	if err != nil {
		return KeySet{}, fmt.Errorf("read HMAC key file: %w", err)
	}
	defer file.Close()
	data, err := io.ReadAll(io.LimitReader(file, maxKeyFileBytes+1))
	if err != nil {
		return KeySet{}, fmt.Errorf("read HMAC key file: %w", err)
	}
	if len(data) > maxKeyFileBytes {
		return KeySet{}, errors.New("HMAC key file exceeds size limit")
	}
	var configured map[string]json.RawMessage
	if err := json.Unmarshal(data, &configured); err != nil || configured == nil {
		return KeySet{}, errors.New("HMAC key file must contain a non-empty active key and optional previous key")
	}
	for field := range configured {
		if field != "active" && field != "previous" {
			return KeySet{}, errors.New("HMAC key file must contain a non-empty active key and optional previous key")
		}
	}
	var active string
	activeData, ok := configured["active"]
	if !ok || json.Unmarshal(activeData, &active) != nil || strings.TrimSpace(active) == "" {
		return KeySet{}, errors.New("HMAC key file must contain a non-empty active key and optional previous key")
	}
	keys := KeySet{Active: []byte(active)}
	if previousData, ok := configured["previous"]; ok {
		var previous string
		if json.Unmarshal(previousData, &previous) != nil || strings.TrimSpace(previous) == "" {
			return KeySet{}, errors.New("HMAC key file must contain a non-empty active key and optional previous key")
		}
		keys.Previous = append(keys.Previous, []byte(previous))
	}
	return keys, nil
}
