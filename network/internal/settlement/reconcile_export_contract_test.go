package settlement

import "testing"

func TestReconciliationExportContractName(t *testing.T) {
	if reconciliationExportFilename != "reconciliation-runs.csv" {
		t.Fatalf("unexpected export filename: %s", reconciliationExportFilename)
	}
}
