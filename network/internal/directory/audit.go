package directory

import (
	"context"
	"encoding/csv"
	"github.com/google/uuid"
	"io"
	"time"
)

type AuditEntry struct {
	HistoryID      uuid.UUID `json:"history_id"`
	KeyID          uuid.UUID `json:"key_id"`
	ParticipantID  uuid.UUID `json:"participant_id"`
	OperationType  string    `json:"operation_type"`
	FromStatus     string    `json:"from_status,omitempty"`
	ToStatus       string    `json:"to_status"`
	Reason         string    `json:"reason"`
	IdempotencyKey string    `json:"idempotency_key,omitempty"`
	OccurredAt     time.Time `json:"occurred_at"`
}

func (s *Store) Audit(ctx context.Context, participantID uuid.UUID, offset, limit int) ([]AuditEntry, error) {
	if limit <= 0 || limit > 10000 {
		limit = 10000
	}
	if offset < 0 {
		offset = 0
	}
	rows, err := s.db.QueryContext(ctx, `SELECT history_id,key_id,participant_id,operation_type,COALESCE(from_status,''),to_status,reason,COALESCE(idempotency_key,''),occurred_at FROM directory_key_history WHERE ($1::uuid IS NULL OR participant_id=$1) ORDER BY occurred_at DESC,history_id DESC OFFSET $2 LIMIT $3`, nullableUUID(participantID), offset, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	entries := make([]AuditEntry, 0)
	for rows.Next() {
		var entry AuditEntry
		if err := rows.Scan(&entry.HistoryID, &entry.KeyID, &entry.ParticipantID, &entry.OperationType, &entry.FromStatus, &entry.ToStatus, &entry.Reason, &entry.IdempotencyKey, &entry.OccurredAt); err != nil {
			return nil, err
		}
		entries = append(entries, entry)
	}
	return entries, rows.Err()
}

func nullableUUID(value uuid.UUID) any {
	if value == uuid.Nil {
		return nil
	}
	return value
}

func (s *Store) ExportAudit(ctx context.Context, participantID uuid.UUID, w io.Writer) error {
	entries, err := s.Audit(ctx, participantID, 0, 10000)
	if err != nil {
		return err
	}
	writer := csv.NewWriter(w)
	if err := writer.Write([]string{"history_id", "key_id", "participant_id", "operation_type", "from_status", "to_status", "reason", "idempotency_key", "occurred_at"}); err != nil {
		return err
	}
	for _, entry := range entries {
		if err := writer.Write([]string{entry.HistoryID.String(), entry.KeyID.String(), entry.ParticipantID.String(), entry.OperationType, entry.FromStatus, entry.ToStatus, entry.Reason, entry.IdempotencyKey, entry.OccurredAt.UTC().Format(time.RFC3339Nano)}); err != nil {
			return err
		}
	}
	writer.Flush()
	return writer.Error()
}
