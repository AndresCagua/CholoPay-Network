package adapterauth

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestLoadRejectsInvalidPreviousKey(t *testing.T) {
	cases := map[string]string{
		"empty":      `{"active":"active-key","previous":""}`,
		"whitespace": `{"active":"active-key","previous":"   "}`,
		"null":       `{"active":"active-key","previous":null}`,
		"wrong type": `{"active":"active-key","previous":7}`,
	}
	for name, content := range cases {
		t.Run(name, func(t *testing.T) {
			path := filepath.Join(t.TempDir(), "keys.json")
			if err := os.WriteFile(path, []byte(content), 0o600); err != nil {
				t.Fatal(err)
			}
			if _, err := Load(path, "legacy-secret"); err == nil {
				t.Fatal("Load accepted a malformed previous key")
			}
		})
	}
}

func TestLoadAllowsOmittedPreviousKey(t *testing.T) {
	path := filepath.Join(t.TempDir(), "keys.json")
	if err := os.WriteFile(path, []byte(`{"active":"active-key"}`), 0o600); err != nil {
		t.Fatal(err)
	}
	keys, err := Load(path, "")
	if err != nil {
		t.Fatal(err)
	}
	if string(keys.Active) != "active-key" || len(keys.Previous) != 0 {
		t.Fatalf("unexpected key set: active=%q previous=%d", keys.Active, len(keys.Previous))
	}
}

func TestLoadRejectsKeyFileLargerThan16KiB(t *testing.T) {
	const limit = 16 * 1024
	path := filepath.Join(t.TempDir(), "keys.json")
	content := []byte(`{"active":"active-key"}`)
	content = append(content, []byte(strings.Repeat(" ", limit-len(content)))...)
	if len(content) != limit {
		t.Fatalf("test fixture is %d bytes, want %d", len(content), limit)
	}
	if err := os.WriteFile(path, content, 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := Load(path, ""); err != nil {
		t.Fatalf("Load rejected a file at the size limit: %v", err)
	}

	content = append(content, ' ')
	if err := os.WriteFile(path, content, 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := Load(path, ""); err == nil {
		t.Fatal("Load accepted a key file larger than 16 KiB")
	}
}
