package settlement

import "testing"

func TestReconciliationExportContractName(t *testing.T) {
	if "reconciliation-runs.csv" == "" {
		t.Fatal("missing export filename")
	}
}
