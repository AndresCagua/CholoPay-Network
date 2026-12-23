package settlement

import "testing"

func TestReconciliationPageBoundsAreStable(t *testing.T) {
	if got := reconciliationPageValue(-1, 500); got[0] != 0 || got[1] != 100 {
		t.Fatalf("unexpected page: %v", got)
	}
}
