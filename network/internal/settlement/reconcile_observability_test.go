package settlement

import (
	"context"
	"github.com/google/uuid"
	"os"
	"testing"
)

func TestReconciliationEvidenceUsesDurableTables(t *testing.T) {
	if os.Getenv("NETWORK_DB_URL") == "" {
		t.Skip("NETWORK_DB_URL es necesario para la prueba de integración de Docker")
	}
	db, store := testStore(t)
	defer db.Close()
	if _, err := store.ListReconciliationRuns(context.Background(), 0, 1); err != nil {
		t.Fatal(err)
	}
	if _, err := store.ReconciliationDifferences(context.Background(), uuid.New(), 0, 1); err != nil {
		t.Fatal(err)
	}
}
