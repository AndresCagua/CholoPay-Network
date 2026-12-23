package settlement

import (
	"context"
	"encoding/csv"
	"fmt"
	"github.com/google/uuid"
	"io"
	"time"
)

type ReconciliationSummary struct {
	RunID           uuid.UUID  `json:"run_id"`
	StartedAt       time.Time  `json:"started_at"`
	CompletedAt     *time.Time `json:"completed_at,omitempty"`
	DifferenceCount int        `json:"difference_count"`
}

func (s *Store) ListReconciliationRuns(ctx context.Context, offset, limit int) ([]ReconciliationSummary, error) {
	if limit <= 0 || limit > 10000 {
		limit = 10000
	}
	if offset < 0 {
		offset = 0
	}
	rows, err := s.db.QueryContext(ctx, `SELECT run_id,started_at,completed_at,difference_count FROM reconciliation_run ORDER BY started_at DESC,run_id DESC OFFSET $1 LIMIT $2`, offset, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	result := make([]ReconciliationSummary, 0)
	for rows.Next() {
		var item ReconciliationSummary
		if err := rows.Scan(&item.RunID, &item.StartedAt, &item.CompletedAt, &item.DifferenceCount); err != nil {
			return nil, err
		}
		result = append(result, item)
	}
	return result, rows.Err()
}

func (s *Store) ExportReconciliation(ctx context.Context, w io.Writer) error {
	rows, err := s.ListReconciliationRuns(ctx, 0, 10000)
	if err != nil {
		return err
	}
	out := csv.NewWriter(w)
	if err := out.Write([]string{"run_id", "started_at", "completed_at", "difference_count"}); err != nil {
		return err
	}
	for _, item := range rows {
		completed := ""
		if item.CompletedAt != nil {
			completed = item.CompletedAt.UTC().Format(time.RFC3339Nano)
		}
		if err := out.Write([]string{item.RunID.String(), item.StartedAt.UTC().Format(time.RFC3339Nano), completed, fmt.Sprint(item.DifferenceCount)}); err != nil {
			return err
		}
	}
	out.Flush()
	return out.Error()
}
