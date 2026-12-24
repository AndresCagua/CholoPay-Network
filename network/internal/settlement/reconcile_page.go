package settlement

import (
	"context"
	"github.com/google/uuid"
)

func (s *Store) ReconciliationDifferences(ctx context.Context, runID uuid.UUID, offset, limit int) ([]Difference, error) {
	if offset < 0 {
		offset = 0
	}
	if limit <= 0 || limit > 10000 {
		limit = 10000
	}
	rows, err := s.db.QueryContext(ctx, `SELECT difference_id,run_id,transfer_id,delivery_id,code,detail FROM reconciliation_difference WHERE run_id=$1 ORDER BY observed_at,difference_id OFFSET $2 LIMIT $3`, runID, offset, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	result := make([]Difference, 0)
	for rows.Next() {
		var item Difference
		if err := rows.Scan(&item.DifferenceID, &item.RunID, &item.TransferID, &item.DeliveryID, &item.Code, &item.Detail); err != nil {
			return nil, err
		}
		result = append(result, item)
	}
	return result, rows.Err()
}
