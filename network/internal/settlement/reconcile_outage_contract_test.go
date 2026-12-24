package settlement

import (
	"context"
	"os"
	"testing"
)

func TestReconciliationOutageUsesBoundedErrorPath(t *testing.T) {
	if os.Getenv("NETWORK_DB_URL") == "" {
		t.Skip("NETWORK_DB_URL es necesario para la prueba de integración de Docker")
	}
	db, store := testStore(t)
	defer db.Close()
	db.Close()
	if _, err := store.ListReconciliationRuns(context.Background(), 0, 1); err == nil {
		t.Fatal("se esperaba un error controlado con la base cerrada")
	}
}
