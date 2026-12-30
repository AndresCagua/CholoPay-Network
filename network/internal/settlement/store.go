package settlement

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"regexp"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/cholopay/network/internal/instruction"
	"github.com/google/uuid"
)

type Direction string

const (
	Debit  Direction = "DEBIT"
	Credit Direction = "CREDIT"
)

type Entry struct {
	ParticipantID uuid.UUID
	AmountMinor   int64
	Direction     Direction
	Currency      string
}
type Journal struct {
	JournalID                uuid.UUID
	TransferID               uuid.UUID
	IdempotencyKey           string
	RequestHash              string
	SourceParticipantID      uuid.UUID
	DestinationParticipantID uuid.UUID
	AmountMinor              int64
	Currency                 string
	CorrelationID            uuid.UUID
	DestinationAccountID     uuid.UUID
	ClearingAccountID        uuid.UUID
	Entries                  []Entry
}

type Store struct{ db *sql.DB }

type OperatorAccountRequest struct {
	ParticipantID       uuid.UUID
	OpeningBalanceMinor int64
	Currency            string
	IdempotencyKey      string
	Reason              string
}

type OperatorFundingRequest struct {
	ParticipantID  uuid.UUID
	AmountMinor    int64
	Currency       string
	IdempotencyKey string
	Reason         string
}

type OperatorAccountResult struct {
	OperationID      uuid.UUID
	FundingJournalID uuid.UUID
	ParticipantID    uuid.UUID
	BalanceMinor     int64
	Currency         string
	Status           string
	Replayed         bool
}

type SettlementAccountView struct {
	ParticipantID uuid.UUID
	BalanceMinor  int64
	Currency      string
	CreatedAt     time.Time
	UpdatedAt     time.Time
}

type SettlementHistoryEntry struct {
	EventID                  string    `json:"event_id"`
	EventType                string    `json:"event_type"`
	OperationID              string    `json:"operation_id,omitempty"`
	TransferID               string    `json:"transfer_id,omitempty"`
	JournalID                string    `json:"journal_id"`
	SourceParticipantID      string    `json:"source_participant_id,omitempty"`
	DestinationParticipantID string    `json:"destination_participant_id,omitempty"`
	Direction                string    `json:"direction"`
	AmountMinor              int64     `json:"amount_minor"`
	Currency                 string    `json:"currency"`
	Reason                   string    `json:"reason,omitempty"`
	OccurredAt               time.Time `json:"occurred_at"`
}

var (
	ErrAccountExists              = errors.New("la cuenta de liquidación ya existe")
	ErrFundingIdempotencyConflict = errors.New("la clave de fondeo ya se usó con una solicitud diferente")
	ErrInvalidFunding             = errors.New("la solicitud de fondeo es inválida")
	ErrParticipantUnavailable     = errors.New("el participante o la red no están disponibles")
	ErrSettlementAccountNotFound  = errors.New("la cuenta de liquidación no existe")
)

const maxOperatorFundingMinor int64 = 100000000

func NewStore(db *sql.DB) *Store { return &Store{db: db} }

type qrCaptureEvidenceRequest struct {
	TransferID               uuid.UUID `json:"transfer_id"`
	ProtocolVersion          string    `json:"protocol_version"`
	SourceParticipantID      uuid.UUID `json:"source_participant_id"`
	SourceAccountID          uuid.UUID `json:"source_account_id"`
	DestinationParticipantID uuid.UUID `json:"destination_participant_id"`
	DestinationAccountID     uuid.UUID `json:"destination_account_id"`
	ClearingAccountID        uuid.UUID `json:"clearing_account_id"`
	AmountMinor              int64     `json:"amount_minor"`
	Currency                 string    `json:"currency"`
	PaymentFingerprint       string    `json:"payment_fingerprint"`
	ClaimDigest              string    `json:"claim_digest"`
	InstructionRequestHash   string    `json:"instruction_request_hash"`
	CorrelationID            uuid.UUID `json:"correlation_id"`
	ReservationID            uuid.UUID `json:"reservation_id"`
	PayerBankJournalID       uuid.UUID `json:"payer_bank_journal_id"`
	CaptureID                uuid.UUID `json:"capture_id"`
}

type qrCaptureEvidence struct {
	qrCaptureEvidenceRequest
	State     string    `json:"state"`
	CreatedAt time.Time `json:"created_at"`
}

var ErrQRCaptureConflict = errors.New("la evidencia de captura QR entra en conflicto")
var ErrQRCaptureNotEligible = errors.New("la captura QR requiere un journal central SETTLED exacto")

func (s *Store) RecordQRCapture(ctx context.Context, request qrCaptureEvidenceRequest) (qrCaptureEvidence, bool, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return qrCaptureEvidence{}, false, err
	}
	defer tx.Rollback()
	if _, err = tx.ExecContext(ctx, `SELECT pg_advisory_xact_lock(hashtext($1))`, "qr-capture:"+request.TransferID.String()); err != nil {
		return qrCaptureEvidence{}, false, err
	}
	var existing qrCaptureEvidence
	err = tx.QueryRowContext(ctx, `SELECT transfer_id,protocol_version,source_participant_id,source_account_id,destination_participant_id,destination_account_id,clearing_account_id,amount_minor,currency,payment_fingerprint,claim_digest,instruction_request_hash,correlation_id,reservation_id,payer_bank_journal_id,capture_id,state,created_at FROM qr_capture_evidence WHERE transfer_id=$1 FOR UPDATE`, request.TransferID).Scan(
		&existing.TransferID, &existing.ProtocolVersion, &existing.SourceParticipantID, &existing.SourceAccountID, &existing.DestinationParticipantID, &existing.DestinationAccountID, &existing.ClearingAccountID, &existing.AmountMinor, &existing.Currency, &existing.PaymentFingerprint, &existing.ClaimDigest, &existing.InstructionRequestHash, &existing.CorrelationID, &existing.ReservationID, &existing.PayerBankJournalID, &existing.CaptureID, &existing.State, &existing.CreatedAt)
	if err == nil {
		if existing.qrCaptureEvidenceRequest != request {
			return qrCaptureEvidence{}, false, ErrQRCaptureConflict
		}
		if err = tx.Commit(); err != nil {
			return qrCaptureEvidence{}, false, err
		}
		return existing, true, nil
	}
	if !errors.Is(err, sql.ErrNoRows) {
		return qrCaptureEvidence{}, false, err
	}
	var stored qrCaptureEvidence
	err = tx.QueryRowContext(ctx, `SELECT j.transfer_id,j.source_participant_id,j.qr_source_account_id,j.destination_participant_id,j.destination_account_id,j.clearing_account_id,j.amount_minor,j.currency,j.qr_payment_fingerprint,j.correlation_id,l.protocol_version,l.claim_digest,i.request_hash FROM settlement_journal j JOIN qr_instruction_link l ON l.transfer_id=j.transfer_id JOIN transfer_instruction i ON i.transfer_id=j.transfer_id WHERE j.transfer_id=$1 AND i.state='SETTLED' AND j.source_participant_id=l.source_participant_id AND j.qr_source_account_id=l.source_account_id AND j.qr_payment_fingerprint=l.payment_fingerprint AND j.destination_participant_id=i.destination_participant_id AND j.destination_account_id=i.destination_account_id AND j.clearing_account_id=i.clearing_account_id AND j.amount_minor=i.amount_minor AND j.currency=i.currency AND j.correlation_id=i.correlation_id`, request.TransferID).Scan(&stored.TransferID, &stored.SourceParticipantID, &stored.SourceAccountID, &stored.DestinationParticipantID, &stored.DestinationAccountID, &stored.ClearingAccountID, &stored.AmountMinor, &stored.Currency, &stored.PaymentFingerprint, &stored.CorrelationID, &stored.ProtocolVersion, &stored.ClaimDigest, &stored.InstructionRequestHash)
	if errors.Is(err, sql.ErrNoRows) {
		return qrCaptureEvidence{}, false, ErrQRCaptureNotEligible
	}
	if err != nil {
		return qrCaptureEvidence{}, false, err
	}
	stored.ReservationID = request.ReservationID
	stored.PayerBankJournalID = request.PayerBankJournalID
	stored.CaptureID = request.CaptureID
	stored.State = "CAPTURE_COMMITTED"
	if request.ProtocolVersion != stored.ProtocolVersion || request.TransferID != stored.TransferID || request.SourceParticipantID != stored.SourceParticipantID || request.SourceAccountID != stored.SourceAccountID || request.DestinationParticipantID != stored.DestinationParticipantID || request.DestinationAccountID != stored.DestinationAccountID || request.ClearingAccountID != stored.ClearingAccountID || request.AmountMinor != stored.AmountMinor || request.Currency != stored.Currency || request.PaymentFingerprint != stored.PaymentFingerprint || request.ClaimDigest != stored.ClaimDigest || request.InstructionRequestHash != stored.InstructionRequestHash || request.CorrelationID != stored.CorrelationID || request.ReservationID == uuid.Nil || request.PayerBankJournalID == uuid.Nil || request.CaptureID == uuid.Nil {
		return qrCaptureEvidence{}, false, ErrQRCaptureConflict
	}
	if _, err = tx.ExecContext(ctx, `INSERT INTO qr_capture_evidence (transfer_id,protocol_version,source_participant_id,source_account_id,destination_participant_id,destination_account_id,clearing_account_id,amount_minor,currency,payment_fingerprint,claim_digest,instruction_request_hash,correlation_id,reservation_id,payer_bank_journal_id,capture_id,state) VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12,$13,$14,$15,$16,$17)`, request.TransferID, request.ProtocolVersion, request.SourceParticipantID, request.SourceAccountID, request.DestinationParticipantID, request.DestinationAccountID, request.ClearingAccountID, request.AmountMinor, request.Currency, request.PaymentFingerprint, request.ClaimDigest, request.InstructionRequestHash, request.CorrelationID, request.ReservationID, request.PayerBankJournalID, request.CaptureID, "CAPTURE_COMMITTED"); err != nil {
		return qrCaptureEvidence{}, false, err
	}
	if err = tx.QueryRowContext(ctx, `SELECT created_at FROM qr_capture_evidence WHERE transfer_id=$1`, request.TransferID).Scan(&stored.CreatedAt); err != nil {
		return qrCaptureEvidence{}, false, err
	}
	if err = tx.Commit(); err != nil {
		return qrCaptureEvidence{}, false, err
	}
	return stored, false, nil
}

func (s *Store) QRSettlementEvidence(ctx context.Context, transferID, participantID uuid.UUID) (qrSettlementEvidence, error) {
	var owner uuid.UUID
	if err := s.db.QueryRowContext(ctx, `SELECT source_participant_id FROM qr_source_binding WHERE transfer_id=$1`, transferID).Scan(&owner); err != nil {
		return qrSettlementEvidence{}, err
	}
	if owner != participantID {
		return qrSettlementEvidence{}, sql.ErrNoRows
	}
	var evidence qrSettlementEvidence
	err := s.db.QueryRowContext(ctx, `SELECT l.protocol_version, j.transfer_id::text, j.source_participant_id::text, j.qr_source_account_id::text,
		j.destination_participant_id::text, j.destination_account_id::text, j.clearing_account_id::text,
		j.amount_minor, j.currency, j.qr_payment_fingerprint, j.journal_id::text,
		l.claim_digest, i.request_hash, j.correlation_id::text, j.request_hash, j.created_at
		FROM settlement_journal j JOIN qr_source_binding b ON b.transfer_id=j.transfer_id JOIN qr_instruction_link l ON l.transfer_id=j.transfer_id JOIN transfer_instruction i ON i.transfer_id=j.transfer_id
		WHERE j.transfer_id=$1 AND b.source_participant_id=$2
		AND j.source_participant_id=b.source_participant_id
		AND j.qr_source_account_id=b.source_account_id
		AND j.qr_payment_fingerprint=b.request_payload->>'payment_fingerprint'
		AND j.destination_participant_id=(b.request_payload->>'destination_participant_id')::uuid
		AND j.destination_account_id=(b.request_payload->>'destination_account_id')::uuid
		AND j.clearing_account_id=(b.request_payload->>'clearing_account_id')::uuid
		AND j.amount_minor=(b.request_payload->>'amount_minor')::bigint
		AND j.currency=b.request_payload->>'currency'
		AND j.correlation_id=(b.request_payload->>'correlation_id')::uuid`, transferID, participantID).Scan(
		&evidence.ProtocolVersion, &evidence.TransferID, &evidence.SourceParticipantID, &evidence.SourceAccountID,
		&evidence.DestinationParticipantID, &evidence.DestinationAccountID, &evidence.ClearingAccountID,
		&evidence.AmountMinor, &evidence.Currency, &evidence.PaymentFingerprint, &evidence.JournalID,
		&evidence.ClaimDigest, &evidence.InstructionRequestHash, &evidence.CorrelationID, &evidence.RequestHash, &evidence.JournalCreatedAt)
	if err != nil {
		if !errors.Is(err, sql.ErrNoRows) {
			return qrSettlementEvidence{}, err
		}
		var created time.Time
		terminalErr := s.db.QueryRowContext(ctx, `SELECT t.protocol_version,t.transfer_id::text,t.source_participant_id::text,t.source_account_id::text,i.destination_participant_id::text,i.destination_account_id::text,i.clearing_account_id::text,i.amount_minor,i.currency,t.payment_fingerprint,t.claim_digest,t.instruction_request_hash,i.correlation_id::text,t.decision_id::text,t.decision_source,t.authorization_reference,t.created_at FROM qr_terminal_evidence t JOIN qr_instruction_link l ON l.transfer_id=t.transfer_id JOIN transfer_instruction i ON i.transfer_id=t.transfer_id WHERE t.transfer_id=$1 AND t.source_participant_id=$2 AND i.state='REJECTED' AND t.protocol_version=l.protocol_version AND t.source_account_id=l.source_account_id AND t.payment_fingerprint=l.payment_fingerprint AND t.claim_digest=l.claim_digest`, transferID, participantID).Scan(&evidence.ProtocolVersion, &evidence.TransferID, &evidence.SourceParticipantID, &evidence.SourceAccountID, &evidence.DestinationParticipantID, &evidence.DestinationAccountID, &evidence.ClearingAccountID, &evidence.AmountMinor, &evidence.Currency, &evidence.PaymentFingerprint, &evidence.ClaimDigest, &evidence.InstructionRequestHash, &evidence.CorrelationID, &evidence.DecisionID, &evidence.DecisionSource, &evidence.AuthorizationReference, &created)
		if terminalErr != nil {
			return qrSettlementEvidence{}, terminalErr
		}
		if err := s.populateQRIdentity(ctx, transferID, &evidence); err != nil {
			return qrSettlementEvidence{}, err
		}
		evidence.State = "REJECTED_TERMINAL_EVIDENCE"
		evidence.PayerCapture = "NOT_PROVEN"
		evidence.EvidenceHash = qrSettlementEvidenceHash(evidence)
		return evidence, nil
	}
	if err := s.populateQRIdentity(ctx, transferID, &evidence); err != nil {
		return qrSettlementEvidence{}, err
	}
	evidence.State = "SETTLED_JOURNAL_COMMITTED"
	evidence.PayerCapture = "NOT_PROVEN"
	evidence.EvidenceHash = qrSettlementEvidenceHash(evidence)
	return evidence, nil
}

func (s *Store) populateQRIdentity(ctx context.Context, transferID uuid.UUID, evidence *qrSettlementEvidence) error {
	var payload []byte
	if err := s.db.QueryRowContext(ctx, `SELECT request_payload FROM qr_source_binding WHERE transfer_id=$1`, transferID).Scan(&payload); err != nil {
		return err
	}
	var identity struct {
		QRKind        string     `json:"qr_kind"`
		QRPayloadHash string     `json:"qr_payload_hash"`
		QRKeyID       uuid.UUID  `json:"qr_key_id"`
		QRPayloadID   *uuid.UUID `json:"qr_payload_id"`
		QRExpiresAt   *time.Time `json:"qr_expires_at"`
		QRReference   string     `json:"qr_reference"`
	}
	if err := json.Unmarshal(payload, &identity); err != nil {
		return errors.New("identidad QR incompleta")
	}
	// Legacy claims predate durable QR identity fields. Their journal-backed
	// evidence remains recoverable; new claims are validated at claim creation.
	if identity.QRKind == "" && identity.QRPayloadHash == "" && identity.QRKeyID == uuid.Nil {
		return nil
	}
	if identity.QRKind == "" || identity.QRPayloadHash == "" || identity.QRKeyID == uuid.Nil {
		return errors.New("identidad QR incompleta")
	}
	evidence.QRKind = identity.QRKind
	evidence.QRPayloadHash = identity.QRPayloadHash
	evidence.QRKeyID = identity.QRKeyID.String()
	if identity.QRPayloadID != nil {
		evidence.QRPayloadID = identity.QRPayloadID.String()
	}
	if identity.QRExpiresAt != nil {
		evidence.QRExpiresAt = identity.QRExpiresAt.UTC().Format(time.RFC3339Nano)
	}
	evidence.QRReference = identity.QRReference
	return nil
}

func qrSettlementEvidenceHash(e qrSettlementEvidence) string {
	canonical, _ := json.Marshal(struct {
		ProtocolVersion          string    `json:"protocol_version"`
		TransferID               string    `json:"transfer_id"`
		State                    string    `json:"state"`
		SourceParticipantID      string    `json:"source_participant_id"`
		SourceAccountID          string    `json:"source_account_id"`
		DestinationParticipantID string    `json:"destination_participant_id"`
		DestinationAccountID     string    `json:"destination_account_id"`
		ClearingAccountID        string    `json:"clearing_account_id"`
		AmountMinor              int64     `json:"amount_minor"`
		Currency                 string    `json:"currency"`
		PaymentFingerprint       string    `json:"payment_fingerprint"`
		ClaimDigest              string    `json:"claim_digest"`
		InstructionRequestHash   string    `json:"instruction_request_hash"`
		CorrelationID            string    `json:"correlation_id"`
		RequestHash              string    `json:"request_hash,omitempty"`
		JournalID                string    `json:"journal_id,omitempty"`
		DecisionID               string    `json:"decision_id,omitempty"`
		DecisionSource           string    `json:"decision_source,omitempty"`
		AuthorizationReference   string    `json:"authorization_reference,omitempty"`
		JournalCreatedAt         time.Time `json:"journal_created_at,omitempty"`
		PayerCapture             string    `json:"payer_capture"`
		QRKind                   string    `json:"qr_kind,omitempty"`
		QRPayloadHash            string    `json:"qr_payload_hash,omitempty"`
		QRKeyID                  string    `json:"qr_key_id,omitempty"`
		QRPayloadID              string    `json:"qr_payload_id,omitempty"`
		QRExpiresAt              string    `json:"qr_expires_at,omitempty"`
		QRReference              string    `json:"qr_reference,omitempty"`
	}{e.ProtocolVersion, e.TransferID, e.State, e.SourceParticipantID, e.SourceAccountID, e.DestinationParticipantID,
		e.DestinationAccountID, e.ClearingAccountID, e.AmountMinor, e.Currency, e.PaymentFingerprint, e.ClaimDigest,
		e.InstructionRequestHash, e.CorrelationID, e.RequestHash, e.JournalID, e.DecisionID, e.DecisionSource,
		e.AuthorizationReference, e.JournalCreatedAt, e.PayerCapture, e.QRKind, e.QRPayloadHash, e.QRKeyID, e.QRPayloadID, e.QRExpiresAt, e.QRReference})
	digest := sha256.Sum256(canonical)
	return hex.EncodeToString(digest[:])
}

func (s *Store) SettlementAccount(ctx context.Context, participantID uuid.UUID) (SettlementAccountView, error) {
	var account SettlementAccountView
	err := s.db.QueryRowContext(ctx, `SELECT participant_id, balance_minor, currency, created_at, updated_at FROM settlement_account WHERE participant_id=$1`, participantID).Scan(
		&account.ParticipantID, &account.BalanceMinor, &account.Currency, &account.CreatedAt, &account.UpdatedAt,
	)
	return account, err
}

func (s *Store) SettlementHistory(ctx context.Context, participantID uuid.UUID, limit int) ([]SettlementHistoryEntry, error) {
	if participantID == uuid.Nil || limit < 1 || limit > 500 {
		return nil, ErrInvalidFunding
	}
	var exists bool
	if err := s.db.QueryRowContext(ctx, `SELECT EXISTS (SELECT 1 FROM settlement_account WHERE participant_id=$1)`, participantID).Scan(&exists); err != nil {
		return nil, err
	}
	if !exists {
		return nil, sql.ErrNoRows
	}
	rows, err := s.db.QueryContext(ctx, `
		SELECT event_id, event_type, operation_id, transfer_id, journal_id,
		       source_participant_id, destination_participant_id, direction,
		       amount_minor, currency, reason, occurred_at
		FROM (
			SELECT fe.entry_id AS event_id, 'FUNDING' AS event_type,
			       fo.operation_id, NULL::uuid AS transfer_id, fj.journal_id,
			       NULL::uuid AS source_participant_id, fe.participant_id AS destination_participant_id,
			       fe.direction, fe.amount_minor, fe.currency, fj.reason, fe.created_at AS occurred_at
			FROM settlement_funding_entry fe
			JOIN settlement_funding_journal fj ON fj.journal_id=fe.journal_id
			JOIN settlement_funding_operation fo ON fo.operation_id=fj.operation_id
			WHERE fe.participant_id=$1
			UNION ALL
			SELECT se.entry_id, 'SETTLEMENT', NULL::uuid, sj.transfer_id, sj.journal_id,
			       sj.source_participant_id, sj.destination_participant_id,
			       se.direction, se.amount_minor, se.currency, NULL::varchar, se.created_at
			FROM settlement_entry se
			JOIN settlement_journal sj ON sj.journal_id=se.journal_id
			WHERE se.participant_id=$1
		) history
		ORDER BY occurred_at DESC, event_id DESC
		LIMIT $2`, participantID, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	entries := []SettlementHistoryEntry{}
	for rows.Next() {
		var entry SettlementHistoryEntry
		var operationID, transferID, sourceID, destinationID, reason sql.NullString
		if err := rows.Scan(&entry.EventID, &entry.EventType, &operationID, &transferID, &entry.JournalID, &sourceID, &destinationID, &entry.Direction, &entry.AmountMinor, &entry.Currency, &reason, &entry.OccurredAt); err != nil {
			return nil, err
		}
		entry.OperationID, entry.TransferID = operationID.String, transferID.String
		entry.SourceParticipantID, entry.DestinationParticipantID, entry.Reason = sourceID.String, destinationID.String, reason.String
		entries = append(entries, entry)
	}
	return entries, rows.Err()
}

func (s *Store) CreateOperatorAccount(ctx context.Context, request OperatorAccountRequest) (OperatorAccountResult, error) {
	if request.ParticipantID == uuid.Nil || request.OpeningBalanceMinor < 0 || request.Currency != "USD" || request.IdempotencyKey == "" || len(request.IdempotencyKey) > 160 || request.Reason == "" || len(request.Reason) > 256 {
		return OperatorAccountResult{}, ErrInvalidFunding
	}
	requestHash := fundingRequestHash(request)
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return OperatorAccountResult{}, err
	}
	defer tx.Rollback()
	if _, err = tx.ExecContext(ctx, `SELECT pg_advisory_xact_lock(hashtext($1))`, request.IdempotencyKey); err != nil {
		return OperatorAccountResult{}, err
	}
	var existing OperatorAccountResult
	var existingHash string
	err = tx.QueryRowContext(ctx, `SELECT operation_id, participant_id, amount_minor, currency, request_hash FROM settlement_funding_operation WHERE idempotency_key=$1`, request.IdempotencyKey).Scan(&existing.OperationID, &existing.ParticipantID, &existing.BalanceMinor, &existing.Currency, &existingHash)
	if err == nil {
		if existingHash != requestHash {
			return OperatorAccountResult{}, ErrFundingIdempotencyConflict
		}
		existing.Status = "ACTIVE"
		_ = tx.QueryRowContext(ctx, `SELECT journal_id FROM settlement_funding_journal WHERE operation_id=$1`, existing.OperationID).Scan(&existing.FundingJournalID)
		existing.Replayed = true
		return existing, nil
	}
	if !errors.Is(err, sql.ErrNoRows) {
		return OperatorAccountResult{}, err
	}
	var participantStatus, networkStatus string
	err = tx.QueryRowContext(ctx, `SELECT p.status, n.status FROM network_participant p JOIN payment_network n ON n.network_id=p.network_id WHERE p.participant_id=$1 FOR SHARE`, request.ParticipantID).Scan(&participantStatus, &networkStatus)
	if errors.Is(err, sql.ErrNoRows) {
		return OperatorAccountResult{}, ErrInvalidFunding
	}
	if err != nil {
		return OperatorAccountResult{}, err
	}
	if participantStatus != "ACTIVE" || networkStatus != "ACTIVE" {
		return OperatorAccountResult{}, ErrParticipantUnavailable
	}
	var accountExists bool
	err = tx.QueryRowContext(ctx, `SELECT EXISTS (SELECT 1 FROM settlement_account WHERE participant_id=$1)`, request.ParticipantID).Scan(&accountExists)
	if err != nil {
		return OperatorAccountResult{}, err
	}
	if accountExists {
		return OperatorAccountResult{}, ErrAccountExists
	}
	operationID := uuid.New()
	if _, err = tx.ExecContext(ctx, `INSERT INTO settlement_account(participant_id,balance_minor,currency) VALUES ($1,$2,$3)`, request.ParticipantID, request.OpeningBalanceMinor, request.Currency); err != nil {
		return OperatorAccountResult{}, err
	}
	if _, err = tx.ExecContext(ctx, `INSERT INTO settlement_funding_operation(operation_id,participant_id,idempotency_key,request_hash,amount_minor,currency,reason) VALUES ($1,$2,$3,$4,$5,$6,$7)`, operationID, request.ParticipantID, request.IdempotencyKey, requestHash, request.OpeningBalanceMinor, request.Currency, request.Reason); err != nil {
		return OperatorAccountResult{}, err
	}
	var journalID uuid.UUID
	if request.OpeningBalanceMinor > 0 {
		journalID = uuid.New()
		if _, err = tx.ExecContext(ctx, `INSERT INTO settlement_funding_journal(journal_id,operation_id,participant_id,amount_minor,currency,reason) VALUES ($1,$2,$3,$4,$5,$6)`, journalID, operationID, request.ParticipantID, request.OpeningBalanceMinor, request.Currency, request.Reason); err != nil {
			return OperatorAccountResult{}, err
		}
		if _, err = tx.ExecContext(ctx, `INSERT INTO settlement_funding_entry(entry_id,journal_id,account_ref,participant_id,amount_minor,direction,currency) VALUES ($1,$2,'SYNTHETIC_OPERATOR_ISSUANCE',NULL,$3,'DEBIT',$4),($5,$2,'SETTLEMENT_PARTICIPANT',$6,$3,'CREDIT',$4)`, uuid.New(), journalID, request.OpeningBalanceMinor, request.Currency, uuid.New(), request.ParticipantID); err != nil {
			return OperatorAccountResult{}, err
		}
	}
	if err = tx.Commit(); err != nil {
		return OperatorAccountResult{}, err
	}
	return OperatorAccountResult{OperationID: operationID, FundingJournalID: journalID, ParticipantID: request.ParticipantID, BalanceMinor: request.OpeningBalanceMinor, Currency: request.Currency, Status: "ACTIVE"}, nil
}

func (s *Store) FundOperatorAccount(ctx context.Context, request OperatorFundingRequest) (OperatorAccountResult, error) {
	if request.ParticipantID == uuid.Nil || request.AmountMinor <= 0 || request.AmountMinor > maxOperatorFundingMinor ||
		request.Currency != "USD" || strings.TrimSpace(request.IdempotencyKey) == "" || len(request.IdempotencyKey) > 160 ||
		strings.TrimSpace(request.Reason) == "" || utf8.RuneCountInString(request.Reason) > 256 {
		return OperatorAccountResult{}, ErrInvalidFunding
	}
	requestHash := existingAccountFundingHash(request)
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return OperatorAccountResult{}, err
	}
	defer tx.Rollback()
	if _, err = tx.ExecContext(ctx, `SELECT pg_advisory_xact_lock(hashtext($1))`, request.IdempotencyKey); err != nil {
		return OperatorAccountResult{}, err
	}
	var existing OperatorAccountResult
	var existingHash string
	err = tx.QueryRowContext(ctx, `SELECT operation_id,participant_id,amount_minor,currency,request_hash FROM settlement_funding_operation WHERE idempotency_key=$1`, request.IdempotencyKey).
		Scan(&existing.OperationID, &existing.ParticipantID, &existing.BalanceMinor, &existing.Currency, &existingHash)
	if err == nil {
		if existingHash != requestHash || existing.ParticipantID != request.ParticipantID {
			return OperatorAccountResult{}, ErrFundingIdempotencyConflict
		}
		if err := tx.QueryRowContext(ctx, `SELECT balance_minor FROM settlement_account WHERE participant_id=$1`, request.ParticipantID).Scan(&existing.BalanceMinor); err != nil {
			return OperatorAccountResult{}, err
		}
		if err := tx.QueryRowContext(ctx, `SELECT journal_id FROM settlement_funding_journal WHERE operation_id=$1`, existing.OperationID).Scan(&existing.FundingJournalID); err != nil {
			return OperatorAccountResult{}, err
		}
		existing.Status = "ACTIVE"
		existing.Replayed = true
		return existing, nil
	}
	if !errors.Is(err, sql.ErrNoRows) {
		return OperatorAccountResult{}, err
	}
	var participantStatus, networkStatus string
	err = tx.QueryRowContext(ctx, `SELECT p.status,n.status FROM network_participant p JOIN payment_network n ON n.network_id=p.network_id WHERE p.participant_id=$1 FOR SHARE`, request.ParticipantID).
		Scan(&participantStatus, &networkStatus)
	if errors.Is(err, sql.ErrNoRows) {
		return OperatorAccountResult{}, ErrInvalidFunding
	}
	if err != nil {
		return OperatorAccountResult{}, err
	}
	if participantStatus != "ACTIVE" || networkStatus != "ACTIVE" {
		return OperatorAccountResult{}, ErrParticipantUnavailable
	}
	var balanceMinor int64
	var accountCurrency string
	err = tx.QueryRowContext(ctx, `SELECT balance_minor,currency FROM settlement_account WHERE participant_id=$1 FOR UPDATE`, request.ParticipantID).
		Scan(&balanceMinor, &accountCurrency)
	if errors.Is(err, sql.ErrNoRows) {
		return OperatorAccountResult{}, ErrSettlementAccountNotFound
	}
	if err != nil {
		return OperatorAccountResult{}, err
	}
	if accountCurrency != request.Currency {
		return OperatorAccountResult{}, ErrInvalidFunding
	}
	operationID := uuid.New()
	if _, err = tx.ExecContext(ctx, `UPDATE settlement_account SET balance_minor=balance_minor+$1,updated_at=CURRENT_TIMESTAMP WHERE participant_id=$2`, request.AmountMinor, request.ParticipantID); err != nil {
		return OperatorAccountResult{}, err
	}
	if _, err = tx.ExecContext(ctx, `INSERT INTO settlement_funding_operation(operation_id,participant_id,idempotency_key,request_hash,amount_minor,currency,reason) VALUES ($1,$2,$3,$4,$5,$6,$7)`, operationID, request.ParticipantID, request.IdempotencyKey, requestHash, request.AmountMinor, request.Currency, request.Reason); err != nil {
		return OperatorAccountResult{}, err
	}
	journalID := uuid.New()
	if _, err = tx.ExecContext(ctx, `INSERT INTO settlement_funding_journal(journal_id,operation_id,participant_id,amount_minor,currency,reason) VALUES ($1,$2,$3,$4,$5,$6)`, journalID, operationID, request.ParticipantID, request.AmountMinor, request.Currency, request.Reason); err != nil {
		return OperatorAccountResult{}, err
	}
	if _, err = tx.ExecContext(ctx, `INSERT INTO settlement_funding_entry(entry_id,journal_id,account_ref,participant_id,amount_minor,direction,currency) VALUES ($1,$2,'SYNTHETIC_OPERATOR_ISSUANCE',NULL,$3,'DEBIT',$4),($5,$2,'SETTLEMENT_PARTICIPANT',$6,$3,'CREDIT',$4)`, uuid.New(), journalID, request.AmountMinor, request.Currency, uuid.New(), request.ParticipantID); err != nil {
		return OperatorAccountResult{}, err
	}
	if err = tx.Commit(); err != nil {
		return OperatorAccountResult{}, err
	}
	return OperatorAccountResult{OperationID: operationID, FundingJournalID: journalID, ParticipantID: request.ParticipantID,
		BalanceMinor: balanceMinor + request.AmountMinor, Currency: request.Currency, Status: "ACTIVE"}, nil
}

func fundingRequestHash(request OperatorAccountRequest) string {
	value := fmt.Sprintf("%s|%d|%s|%s|%s", request.ParticipantID, request.OpeningBalanceMinor, request.Currency, request.IdempotencyKey, request.Reason)
	hash := sha256.Sum256([]byte(value))
	return hex.EncodeToString(hash[:])
}

func existingAccountFundingHash(request OperatorFundingRequest) string {
	value := fmt.Sprintf("EXISTING_ACCOUNT_FUNDING|%s|%d|%s|%s|%s", request.ParticipantID, request.AmountMinor,
		request.Currency, request.IdempotencyKey, request.Reason)
	hash := sha256.Sum256([]byte(value))
	return hex.EncodeToString(hash[:])
}

func (s *Store) CreateAccount(ctx context.Context, participantID uuid.UUID, balanceMinor int64) error {
	if balanceMinor < 0 {
		return errors.New("el saldo de liquidación no puede ser negativo")
	}
	_, err := s.db.ExecContext(ctx, `INSERT INTO settlement_account(participant_id,balance_minor,currency) VALUES ($1,$2,'USD')`, participantID, balanceMinor)
	return err
}

func (s *Store) SettleReadyOnce(ctx context.Context) (bool, error) {
	var transferID, sourceID, destinationID, destinationAccountID, clearingAccountID, correlationID uuid.UUID
	var instructionKey string
	var amount int64
	err := s.db.QueryRowContext(ctx, `
		SELECT t.transfer_id, t.idempotency_key, t.source_participant_id, t.destination_participant_id,
		       COALESCE(t.destination_account_id, t.destination_participant_id),
		       COALESCE(t.clearing_account_id, t.source_participant_id), t.amount_minor, t.correlation_id
		FROM transfer_instruction t
		JOIN network_participant source_participant ON source_participant.participant_id=t.source_participant_id AND source_participant.status='ACTIVE'
		JOIN payment_network source_network ON source_network.network_id=source_participant.network_id AND source_network.status='ACTIVE'
		JOIN network_participant destination_participant ON destination_participant.participant_id=t.destination_participant_id AND destination_participant.status='ACTIVE'
		JOIN payment_network destination_network ON destination_network.network_id=destination_participant.network_id AND destination_network.status='ACTIVE'
		JOIN settlement_account source_position ON source_position.participant_id=t.source_participant_id AND source_position.currency=t.currency
		JOIN settlement_account destination_position ON destination_position.participant_id=t.destination_participant_id AND destination_position.currency=t.currency
		WHERE t.state='READY_FOR_SETTLEMENT' AND t.amount_minor>0
		  AND t.source_participant_id<>t.destination_participant_id
		  AND source_position.balance_minor>=t.amount_minor
		ORDER BY t.updated_at, t.transfer_id
		LIMIT 1`).Scan(&transferID, &instructionKey, &sourceID, &destinationID, &destinationAccountID, &clearingAccountID, &amount, &correlationID)
	if errors.Is(err, sql.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	_, err = s.Settle(ctx, transferID, sourceID, destinationID, amount, "settlement:"+instructionKey, correlationID, destinationAccountID, clearingAccountID)
	return true, err
}

func (s *Store) Settle(ctx context.Context, transferID, sourceID, destinationID uuid.UUID, amountMinor int64, idempotencyKey string, correlationID uuid.UUID, deliveryAccounts ...uuid.UUID) (Journal, error) {
	if amountMinor <= 0 {
		return Journal{}, errors.New("el importe de liquidación debe ser positivo")
	}
	if sourceID == destinationID {
		return Journal{}, errors.New("los participantes de la liquidación deben ser distintos")
	}
	destinationAccountID, clearingAccountID := destinationID, sourceID
	if len(deliveryAccounts) == 2 {
		destinationAccountID, clearingAccountID = deliveryAccounts[0], deliveryAccounts[1]
	}
	if destinationAccountID == uuid.Nil || clearingAccountID == uuid.Nil || destinationAccountID == clearingAccountID {
		return Journal{}, errors.New("las cuentas de entrega deben ser válidas y distintas")
	}
	requestHash := instruction.RequestHashWithAccounts(sourceID, &destinationID, &destinationAccountID, &clearingAccountID, amountMinor, "USD")
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return Journal{}, err
	}
	defer tx.Rollback()
	if _, err = tx.ExecContext(ctx, "SELECT pg_advisory_xact_lock(hashtext($1))", idempotencyKey); err != nil {
		return Journal{}, err
	}
	qrSourceAccountID, qrPaymentFingerprint, err := qrBindingForSettlement(ctx, tx, transferID, sourceID, destinationID, destinationAccountID, clearingAccountID, amountMinor, correlationID)
	claimNeedsMaterialization := errors.Is(err, ErrQRClaimNotMaterialized)
	if err != nil && !claimNeedsMaterialization {
		return Journal{}, err
	}
	if claimNeedsMaterialization {
		qrSourceAccountID, qrPaymentFingerprint = nil, nil
	}
	var existing Journal
	err = tx.QueryRowContext(ctx, `SELECT journal_id,transfer_id,idempotency_key,request_hash,source_participant_id,destination_participant_id,destination_account_id,clearing_account_id,amount_minor,currency,correlation_id FROM settlement_journal WHERE idempotency_key=$1`, idempotencyKey).Scan(&existing.JournalID, &existing.TransferID, &existing.IdempotencyKey, &existing.RequestHash, &existing.SourceParticipantID, &existing.DestinationParticipantID, &existing.DestinationAccountID, &existing.ClearingAccountID, &existing.AmountMinor, &existing.Currency, &existing.CorrelationID)
	lookupByTransferID := false
	if errors.Is(err, sql.ErrNoRows) && (qrSourceAccountID != nil || claimNeedsMaterialization) {
		err = tx.QueryRowContext(ctx, `SELECT journal_id,transfer_id,idempotency_key,request_hash,source_participant_id,destination_participant_id,destination_account_id,clearing_account_id,amount_minor,currency,correlation_id FROM settlement_journal WHERE transfer_id=$1`, transferID).Scan(&existing.JournalID, &existing.TransferID, &existing.IdempotencyKey, &existing.RequestHash, &existing.SourceParticipantID, &existing.DestinationParticipantID, &existing.DestinationAccountID, &existing.ClearingAccountID, &existing.AmountMinor, &existing.Currency, &existing.CorrelationID)
		lookupByTransferID = err == nil
	}
	if err == nil {
		if (lookupByTransferID || qrSourceAccountID != nil || claimNeedsMaterialization) && existing.TransferID != transferID {
			return Journal{}, ErrIdempotencyConflict
		}
		var storedQRAccount, storedFingerprint sql.NullString
		if scanErr := tx.QueryRowContext(ctx, `SELECT qr_source_account_id::text,qr_payment_fingerprint FROM settlement_journal WHERE journal_id=$1`, existing.JournalID).Scan(&storedQRAccount, &storedFingerprint); scanErr != nil {
			return Journal{}, scanErr
		}
		if !claimNeedsMaterialization && ((qrSourceAccountID == nil) != !storedQRAccount.Valid || (qrSourceAccountID != nil && (!storedQRAccount.Valid || storedQRAccount.String != qrSourceAccountID.(uuid.UUID).String())) || (qrPaymentFingerprint == nil) != !storedFingerprint.Valid || (qrPaymentFingerprint != nil && (!storedFingerprint.Valid || storedFingerprint.String != qrPaymentFingerprint.(string)))) {
			return Journal{}, ErrIdempotencyConflict
		}
		if qrSourceAccountID != nil && existing.CorrelationID != correlationID {
			return Journal{}, ErrIdempotencyConflict
		}
		legacyHash := instruction.RequestHash(existing.SourceParticipantID, &existing.DestinationParticipantID, existing.AmountMinor, existing.Currency)
		if existing.RequestHash != requestHash && !(existing.RequestHash == legacyHash && sameJournalRequest(existing, sourceID, destinationID, destinationAccountID, clearingAccountID, amountMinor)) {
			return Journal{}, ErrIdempotencyConflict
		}
		existing.Entries, err = entries(ctx, tx, existing.JournalID)
		if err != nil {
			return Journal{}, err
		}
		return existing, nil
	}
	if !errors.Is(err, sql.ErrNoRows) {
		return Journal{}, err
	}
	if claimNeedsMaterialization {
		return Journal{}, ErrQRClaimNotMaterialized
	}
	var instructionState string
	if err = tx.QueryRowContext(ctx, `SELECT state FROM transfer_instruction WHERE transfer_id=$1 FOR UPDATE`, transferID).Scan(&instructionState); err != nil {
		return Journal{}, err
	}
	var terminal bool
	if err = tx.QueryRowContext(ctx, `SELECT EXISTS (SELECT 1 FROM qr_terminal_evidence WHERE transfer_id=$1)`, transferID).Scan(&terminal); err != nil {
		return Journal{}, err
	}
	if terminal {
		return Journal{}, ErrQRInstructionTerminal
	}
	if instructionState != "READY_FOR_SETTLEMENT" {
		return Journal{}, errors.New("la transferencia no está lista para liquidación")
	}
	rows, err := tx.QueryContext(ctx, `SELECT participant_id,balance_minor FROM settlement_account WHERE participant_id IN ($1,$2) ORDER BY participant_id FOR UPDATE`, sourceID, destinationID)
	if err != nil {
		return Journal{}, err
	}
	balances := map[uuid.UUID]int64{}
	for rows.Next() {
		var id uuid.UUID
		var balance int64
		if err := rows.Scan(&id, &balance); err != nil {
			rows.Close()
			return Journal{}, err
		}
		balances[id] = balance
	}
	if err := rows.Err(); err != nil {
		rows.Close()
		return Journal{}, err
	}
	rows.Close()
	if len(balances) != 2 {
		return Journal{}, errors.New("no se encontró la cuenta del participante de liquidación")
	}
	if balances[sourceID] < amountMinor {
		return Journal{}, errors.New("posición de liquidación insuficiente")
	}

	journalID := uuid.New()
	if _, err = tx.ExecContext(ctx, `UPDATE settlement_account SET balance_minor=balance_minor-$1,updated_at=CURRENT_TIMESTAMP WHERE participant_id=$2`, amountMinor, sourceID); err != nil {
		return Journal{}, err
	}
	if _, err = tx.ExecContext(ctx, `UPDATE settlement_account SET balance_minor=balance_minor+$1,updated_at=CURRENT_TIMESTAMP WHERE participant_id=$2`, amountMinor, destinationID); err != nil {
		return Journal{}, err
	}
	if _, err = tx.ExecContext(ctx, `INSERT INTO settlement_journal(journal_id,transfer_id,idempotency_key,request_hash,source_participant_id,destination_participant_id,destination_account_id,clearing_account_id,amount_minor,currency,correlation_id,qr_source_account_id,qr_payment_fingerprint) VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,'USD',$10,$11,$12)`, journalID, transferID, idempotencyKey, requestHash, sourceID, destinationID, destinationAccountID, clearingAccountID, amountMinor, correlationID, qrSourceAccountID, qrPaymentFingerprint); err != nil {
		return Journal{}, err
	}
	if _, err = tx.ExecContext(ctx, `INSERT INTO settlement_entry(entry_id,journal_id,participant_id,amount_minor,direction,currency) VALUES ($1,$2,$3,$4,'DEBIT','USD'),($5,$2,$6,$4,'CREDIT','USD')`, uuid.New(), journalID, sourceID, amountMinor, uuid.New(), destinationID); err != nil {
		return Journal{}, err
	}
	if _, err = tx.ExecContext(ctx, `UPDATE transfer_instruction SET state='SETTLED',updated_at=CURRENT_TIMESTAMP WHERE transfer_id=$1 AND state='READY_FOR_SETTLEMENT'`, transferID); err != nil {
		return Journal{}, err
	}
	result := Journal{JournalID: journalID, TransferID: transferID, IdempotencyKey: idempotencyKey, RequestHash: requestHash, SourceParticipantID: sourceID, DestinationParticipantID: destinationID, AmountMinor: amountMinor, Currency: "USD", CorrelationID: correlationID, DestinationAccountID: destinationAccountID, ClearingAccountID: clearingAccountID, Entries: []Entry{{sourceID, amountMinor, Debit, "USD"}, {destinationID, amountMinor, Credit, "USD"}}}
	if err = tx.Commit(); err != nil {
		return Journal{}, err
	}
	return result, nil
}

func qrBindingForSettlement(ctx context.Context, tx *sql.Tx, transferID, sourceID, destinationID, destinationAccountID, clearingAccountID uuid.UUID, amountMinor int64, correlationID uuid.UUID) (any, any, error) {
	var sourceAccountID uuid.UUID
	var idempotencyKey string
	var claimDigest string
	var payload []byte
	var linkedVersion, linkedParticipant, linkedAccount, linkedFingerprint, linkedDigest sql.NullString
	err := tx.QueryRowContext(ctx, `SELECT b.source_account_id,b.idempotency_key,btrim(b.request_digest::text),b.request_payload,
		l.protocol_version,l.source_participant_id::text,l.source_account_id::text,l.payment_fingerprint,l.claim_digest
		FROM qr_source_binding b LEFT JOIN qr_instruction_link l ON l.transfer_id=b.transfer_id
		WHERE b.transfer_id=$1 FOR UPDATE OF b`, transferID).Scan(&sourceAccountID, &idempotencyKey, &claimDigest, &payload, &linkedVersion, &linkedParticipant, &linkedAccount, &linkedFingerprint, &linkedDigest)
	if errors.Is(err, sql.ErrNoRows) {
		return nil, nil, nil
	}
	if err != nil {
		return nil, nil, err
	}
	var binding struct {
		ProtocolVersion          string    `json:"protocol_version"`
		TransferID               uuid.UUID `json:"transfer_id"`
		IdempotencyKey           string    `json:"idempotency_key"`
		SourceParticipantID      uuid.UUID `json:"source_participant_id"`
		DestinationParticipantID uuid.UUID `json:"destination_participant_id"`
		SourceAccountID          uuid.UUID `json:"source_account_id"`
		DestinationAccountID     uuid.UUID `json:"destination_account_id"`
		ClearingAccountID        uuid.UUID `json:"clearing_account_id"`
		AmountMinor              int64     `json:"amount_minor"`
		Currency                 string    `json:"currency"`
		PaymentFingerprint       string    `json:"payment_fingerprint"`
		CorrelationID            uuid.UUID `json:"correlation_id"`
	}
	if json.Unmarshal(payload, &binding) != nil || binding.ProtocolVersion != "p22-qr-v1" || binding.TransferID != transferID || binding.IdempotencyKey != idempotencyKey || binding.SourceAccountID != sourceAccountID || binding.SourceParticipantID != sourceID || binding.DestinationParticipantID != destinationID || binding.DestinationAccountID != destinationAccountID || binding.ClearingAccountID != clearingAccountID || binding.AmountMinor != amountMinor || binding.Currency != "USD" || binding.CorrelationID != correlationID || !qrFingerprintPattern.MatchString(binding.PaymentFingerprint) {
		return nil, nil, ErrIdempotencyConflict
	}
	if linkedVersion.Valid {
		digestMatches, digestErr := instruction.QRBindingDigestMatches(payload, claimDigest)
		if digestErr != nil || !digestMatches || linkedVersion.String != binding.ProtocolVersion || linkedParticipant.String != sourceID.String() || linkedAccount.String != sourceAccountID.String() || linkedFingerprint.String != binding.PaymentFingerprint || linkedDigest.String != claimDigest {
			return nil, nil, ErrIdempotencyConflict
		}
	} else {
		return sourceAccountID, binding.PaymentFingerprint, ErrQRClaimNotMaterialized
	}
	return sourceAccountID, binding.PaymentFingerprint, nil
}

var qrFingerprintPattern = regexp.MustCompile(`^[0-9a-f]{64}$`)

func entries(ctx context.Context, tx *sql.Tx, journalID uuid.UUID) ([]Entry, error) {
	rows, err := tx.QueryContext(ctx, `SELECT participant_id,amount_minor,direction,currency FROM settlement_entry WHERE journal_id=$1 ORDER BY entry_id`, journalID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var result []Entry
	for rows.Next() {
		var entry Entry
		if err := rows.Scan(&entry.ParticipantID, &entry.AmountMinor, &entry.Direction, &entry.Currency); err != nil {
			return nil, err
		}
		result = append(result, entry)
	}
	return result, rows.Err()
}

func (j Journal) Balanced() bool {
	if len(j.Entries) != 2 {
		return false
	}
	return j.Entries[0].AmountMinor == j.Entries[1].AmountMinor && j.Entries[0].Direction == Debit && j.Entries[1].Direction == Credit
}

func sameJournalRequest(j Journal, sourceID, destinationID, destinationAccountID, clearingAccountID uuid.UUID, amountMinor int64) bool {
	return j.SourceParticipantID == sourceID && j.DestinationParticipantID == destinationID && j.DestinationAccountID == destinationAccountID && j.ClearingAccountID == clearingAccountID && j.AmountMinor == amountMinor && j.Currency == "USD"
}

var ErrIdempotencyConflict = fmt.Errorf("la clave de idempotencia de liquidación ya se usó con una solicitud diferente")
var ErrQRClaimNotMaterialized = errors.New("el vínculo QR debe materializarse antes de liquidar")
var ErrQRInstructionTerminal = errors.New("la instrucción QR tiene una decisión terminal")
