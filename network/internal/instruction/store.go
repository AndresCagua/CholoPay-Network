package instruction

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"errors"
	"fmt"
	"github.com/cholopay/network/internal/transfer"
	"github.com/google/uuid"
)

type Instruction struct {
	TransferID               uuid.UUID
	IdempotencyKey           string
	RequestHash              string
	SourceParticipantID      uuid.UUID
	DestinationParticipantID *uuid.UUID
	DestinationAccountID     *uuid.UUID
	ClearingAccountID        *uuid.UUID
	AmountMinor              int64
	Currency                 string
	State                    transfer.State
	SchemaVersion            int
	CorrelationID            uuid.UUID
	CausationID              *uuid.UUID
}

type Store struct{ db *sql.DB }

func NewStore(db *sql.DB) *Store                              { return &Store{db: db} }
func (s *Store) BeginTx(ctx context.Context) (*sql.Tx, error) { return s.db.BeginTx(ctx, nil) }
func RequestHash(source uuid.UUID, destination *uuid.UUID, amount int64, currency string) string {
	return requestHash(source, destination, nil, nil, amount, currency)
}

func RequestHashWithAccounts(source uuid.UUID, destination, destinationAccount, clearingAccount *uuid.UUID, amount int64, currency string) string {
	return requestHash(source, destination, destinationAccount, clearingAccount, amount, currency)
}

func requestHash(source uuid.UUID, destination, destinationAccount, clearingAccount *uuid.UUID, amount int64, currency string) string {
	value := func(id *uuid.UUID) string {
		if id == nil {
			return ""
		}
		return id.String()
	}
	sum := sha256.Sum256([]byte(fmt.Sprintf("%s:%s:%s:%s:%d:%s", source, value(destination), value(destinationAccount), value(clearingAccount), amount, currency)))
	return hex.EncodeToString(sum[:])
}
func (s *Store) Create(ctx context.Context, instruction Instruction) (Instruction, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return Instruction{}, err
	}
	defer tx.Rollback()
	existing, err := s.CreateTx(ctx, tx, instruction)
	if err != nil {
		return Instruction{}, err
	}
	if err := tx.Commit(); err != nil {
		return Instruction{}, err
	}
	return existing, nil
}
func (s *Store) CreateTx(ctx context.Context, tx *sql.Tx, instruction Instruction) (Instruction, error) {
	if instruction.TransferID == uuid.Nil {
		instruction.TransferID = uuid.New()
	}
	if instruction.RequestHash == "" {
		instruction.RequestHash = RequestHashWithAccounts(instruction.SourceParticipantID, instruction.DestinationParticipantID, instruction.DestinationAccountID, instruction.ClearingAccountID, instruction.AmountMinor, instruction.Currency)
	}
	if instruction.SchemaVersion == 0 {
		instruction.SchemaVersion = 1
	}
	if instruction.State == "" {
		instruction.State = transfer.Created
	}
	_, err := tx.ExecContext(ctx, `INSERT INTO transfer_instruction (transfer_id,idempotency_key,request_hash,source_participant_id,destination_participant_id,destination_account_id,clearing_account_id,amount_minor,currency,state,schema_version,correlation_id,causation_id) VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12,$13) ON CONFLICT (idempotency_key) DO NOTHING`, instruction.TransferID, instruction.IdempotencyKey, instruction.RequestHash, instruction.SourceParticipantID, instruction.DestinationParticipantID, instruction.DestinationAccountID, instruction.ClearingAccountID, instruction.AmountMinor, instruction.Currency, instruction.State, instruction.SchemaVersion, instruction.CorrelationID, instruction.CausationID)
	if err != nil {
		return Instruction{}, err
	}
	var existing Instruction
	err = tx.QueryRowContext(ctx, `SELECT transfer_id,idempotency_key,request_hash,source_participant_id,destination_participant_id,destination_account_id,clearing_account_id,amount_minor,currency,state,schema_version,correlation_id,causation_id FROM transfer_instruction WHERE idempotency_key=$1 FOR UPDATE`, instruction.IdempotencyKey).Scan(&existing.TransferID, &existing.IdempotencyKey, &existing.RequestHash, &existing.SourceParticipantID, &existing.DestinationParticipantID, &existing.DestinationAccountID, &existing.ClearingAccountID, &existing.AmountMinor, &existing.Currency, &existing.State, &existing.SchemaVersion, &existing.CorrelationID, &existing.CausationID)
	if err != nil {
		return Instruction{}, err
	}
	if existing.RequestHash != instruction.RequestHash && !(legacyRequestHash(existing) == existing.RequestHash && sameRequest(existing, instruction)) {
		return Instruction{}, ErrIdempotencyConflict
	}
	return existing, nil
}
func (s *Store) MarkFundsReserved(ctx context.Context, id, causation uuid.UUID) error {
	return s.Advance(ctx, id, transfer.FundsReserved, causation)
}

func (s *Store) MarkReadyForSettlement(ctx context.Context, id, causation uuid.UUID) error {
	return s.Advance(ctx, id, transfer.ReadyForSettlement, causation)
}

func (s *Store) AdvanceQR(ctx context.Context, id, source uuid.UUID, next transfer.State, causation uuid.UUID) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var storedSource uuid.UUID
	var linked bool
	if err = tx.QueryRowContext(ctx, `SELECT source_participant_id FROM transfer_instruction WHERE transfer_id=$1 AND (EXISTS (SELECT 1 FROM qr_source_binding WHERE transfer_id=$1) OR EXISTS (SELECT 1 FROM qr_instruction_link WHERE transfer_id=$1)) FOR UPDATE`, id).Scan(&storedSource); err != nil {
		return err
	}
	linked = storedSource != uuid.Nil
	if !linked || storedSource != source {
		return errors.New("participante QR no autorizado")
	}
	var current transfer.State
	if err = tx.QueryRowContext(ctx, "SELECT state FROM transfer_instruction WHERE transfer_id=$1", id).Scan(&current); err != nil {
		return err
	}
	if qrTransitionAlreadyPassed(current, next) {
		if err := validateQRCausationReplay(ctx, tx, id, next, causation); err != nil {
			return err
		}
		return tx.Commit()
	}
	return s.advanceTx(ctx, tx, id, next, causation)
}

func qrTransitionAlreadyPassed(current, requested transfer.State) bool {
	switch requested {
	case transfer.Validating:
		return current == transfer.FundsReserved || current == transfer.ReadyForSettlement || current == transfer.Settled || current == transfer.CreditPending || current == transfer.Completed
	case transfer.FundsReserved:
		return current == transfer.ReadyForSettlement || current == transfer.Settled || current == transfer.CreditPending || current == transfer.Completed
	case transfer.ReadyForSettlement:
		return current == transfer.Settled || current == transfer.CreditPending || current == transfer.Completed
	default:
		return false
	}
}

func (s *Store) Advance(ctx context.Context, id uuid.UUID, next transfer.State, causation uuid.UUID) error {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	return s.advanceTx(ctx, tx, id, next, causation)
}

func (s *Store) advanceTx(ctx context.Context, tx *sql.Tx, id uuid.UUID, next transfer.State, causation uuid.UUID) error {
	var err error
	var current transfer.State
	if err := tx.QueryRowContext(ctx, "SELECT state FROM transfer_instruction WHERE transfer_id=$1 FOR UPDATE", id).Scan(&current); err != nil {
		return err
	}
	var terminal bool
	if err := tx.QueryRowContext(ctx, "SELECT EXISTS (SELECT 1 FROM qr_terminal_evidence WHERE transfer_id=$1)", id).Scan(&terminal); err != nil {
		return err
	}
	var qrLinked bool
	if err := tx.QueryRowContext(ctx, "SELECT EXISTS (SELECT 1 FROM qr_source_binding WHERE transfer_id=$1) OR EXISTS (SELECT 1 FROM qr_instruction_link WHERE transfer_id=$1)", id).Scan(&qrLinked); err != nil {
		return err
	}
	if qrLinked && (next == transfer.Rejected || next == transfer.Expired) {
		return ErrQRTerminalEvidenceRequired
	}
	if terminal {
		return ErrQRTerminalTooLate
	}
	if current == next {
		if qrLinked {
			if err := validateQRCausationReplay(ctx, tx, id, next, causation); err != nil {
				return err
			}
			return tx.Commit()
		}
		var previous uuid.UUID
		if err = tx.QueryRowContext(ctx, "SELECT causation_id FROM transfer_instruction WHERE transfer_id=$1", id).Scan(&previous); err != nil {
			return err
		}
		if previous == causation {
			return tx.Commit()
		}
		return errors.New("la transición ya fue aplicada con otra causación")
	}
	if err = transfer.Advance(current, next); err != nil {
		return err
	}
	if _, err = tx.ExecContext(ctx, "UPDATE transfer_instruction SET state=$1,causation_id=$2,updated_at=CURRENT_TIMESTAMP WHERE transfer_id=$3", next, causation, id); err != nil {
		return err
	}
	if qrLinked {
		if _, err = tx.ExecContext(ctx, `INSERT INTO qr_transition_causation (transfer_id, state, causation_id) VALUES ($1,$2,$3)`, id, next, causation); err != nil {
			return err
		}
	}
	return tx.Commit()
}
func validateQRCausationReplay(ctx context.Context, tx *sql.Tx, id uuid.UUID, next transfer.State, causation uuid.UUID) error {
	var recorded uuid.UUID
	err := tx.QueryRowContext(ctx, `SELECT causation_id FROM qr_transition_causation WHERE transfer_id=$1 AND state=$2`, id, next).Scan(&recorded)
	if err == sql.ErrNoRows {
		// Pre-V17 rows only retained the latest causation, so their older
		// transition history cannot be reconstructed. Preserve their legacy
		// no-op replay behavior rather than inventing an identity.
		return nil
	}
	if err != nil {
		return err
	}
	if recorded != causation {
		return errors.New("la transición ya fue aplicada con otra causación")
	}
	return nil
}

func (s *Store) Get(ctx context.Context, id uuid.UUID) (Instruction, error) {
	var result Instruction
	err := s.db.QueryRowContext(ctx, "SELECT transfer_id,idempotency_key,request_hash,source_participant_id,destination_participant_id,destination_account_id,clearing_account_id,amount_minor,currency,state,schema_version,correlation_id,causation_id FROM transfer_instruction WHERE transfer_id=$1", id).Scan(&result.TransferID, &result.IdempotencyKey, &result.RequestHash, &result.SourceParticipantID, &result.DestinationParticipantID, &result.DestinationAccountID, &result.ClearingAccountID, &result.AmountMinor, &result.Currency, &result.State, &result.SchemaVersion, &result.CorrelationID, &result.CausationID)
	return result, err
}

func legacyRequestHash(value Instruction) string {
	return RequestHash(value.SourceParticipantID, value.DestinationParticipantID, value.AmountMinor, value.Currency)
}

func sameRequest(left, right Instruction) bool {
	return left.SourceParticipantID == right.SourceParticipantID && equalUUID(left.DestinationParticipantID, right.DestinationParticipantID) && equalUUID(left.DestinationAccountID, right.DestinationAccountID) && equalUUID(left.ClearingAccountID, right.ClearingAccountID) && left.AmountMinor == right.AmountMinor && left.Currency == right.Currency
}

func equalUUID(left, right *uuid.UUID) bool {
	if left == nil || right == nil {
		return left == right
	}
	return *left == *right
}

var ErrQRTerminalEvidenceRequired = errors.New("la instrucción QR requiere evidencia terminal autenticada")

var ErrIdempotencyConflict = errors.New("la clave de idempotencia ya se usó con una solicitud diferente")
