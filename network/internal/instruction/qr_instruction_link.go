package instruction

import (
	"context"
	"crypto/sha256"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"strings"

	"github.com/cholopay/network/internal/transfer"
	"github.com/google/uuid"
)

var ErrQRBindingNotFound = errors.New("vínculo QR no encontrado")

type qrInstructionLinkRequest struct {
	TransferID          uuid.UUID `json:"transfer_id"`
	SourceParticipantID uuid.UUID `json:"source_participant_id"`
}

func (h *Handler) materializeQRInstructionLink(w http.ResponseWriter, r *http.Request) {
	body, err := io.ReadAll(io.LimitReader(r.Body, 16385))
	if err != nil || len(body) > 16384 {
		http.Error(w, "solicitud inválida", http.StatusBadRequest)
		return
	}
	var request qrInstructionLinkRequest
	decoder := json.NewDecoder(strings.NewReader(string(body)))
	decoder.DisallowUnknownFields()
	if decoder.Decode(&request) != nil || decoder.Decode(&struct{}{}) != io.EOF || request.TransferID == uuid.Nil || request.SourceParticipantID == uuid.Nil {
		http.Error(w, "solicitud inválida", http.StatusBadRequest)
		return
	}
	if !qrParticipantAuthorized(r, request.SourceParticipantID) {
		http.Error(w, "autenticación requerida", http.StatusUnauthorized)
		return
	}
	if h.store == nil || h.store.db == nil {
		http.Error(w, "almacenamiento no disponible", http.StatusServiceUnavailable)
		return
	}
	result, err := h.store.MaterializeQRInstructionLink(r.Context(), request.TransferID, request.SourceParticipantID)
	switch {
	case errors.Is(err, ErrQRBindingNotFound):
		http.Error(w, "vínculo QR no encontrado", http.StatusNotFound)
		return
	case errors.Is(err, ErrIdempotencyConflict):
		http.Error(w, "conflicto de vínculo QR", http.StatusConflict)
		return
	case errors.Is(err, errQRReceiverClearingConfig):
		http.Error(w, "configuración de clearing QR no disponible o no coincide", http.StatusServiceUnavailable)
		return
	case err != nil:
		http.Error(w, "no se pudo materializar la instrucción QR", http.StatusInternalServerError)
		return
	}
	writeJSON(w, http.StatusAccepted, map[string]any{"transfer_id": result.TransferID, "state": result.State})
}

func (s *Store) MaterializeQRInstructionLink(ctx context.Context, transferID, sourceParticipantID uuid.UUID) (Instruction, error) {
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return Instruction{}, err
	}
	defer tx.Rollback()
	if _, err := tx.ExecContext(ctx, `SELECT pg_advisory_xact_lock(hashtext($1))`, "qr-instruction-link:"+transferID.String()); err != nil {
		return Instruction{}, err
	}
	var deliveryTable sql.NullString
	if err := tx.QueryRowContext(ctx, `SELECT to_regclass('settlement_delivery')`).Scan(&deliveryTable); err != nil {
		return Instruction{}, err
	}
	if deliveryTable.Valid {
		var deliveries int
		if err := tx.QueryRowContext(ctx, `SELECT count(*) FROM settlement_delivery WHERE transfer_id=$1`, transferID).Scan(&deliveries); err != nil {
			return Instruction{}, err
		}
		if deliveries > 0 {
			return Instruction{}, ErrIdempotencyConflict
		}
	}

	var storedSourceParticipant, storedSourceAccount uuid.UUID
	var idempotencyKey, requestDigest string
	var payload []byte
	err = tx.QueryRowContext(ctx, `SELECT source_participant_id,source_account_id,idempotency_key,btrim(request_digest::text),request_payload FROM qr_source_binding WHERE transfer_id=$1 FOR UPDATE`, transferID).Scan(&storedSourceParticipant, &storedSourceAccount, &idempotencyKey, &requestDigest, &payload)
	if errors.Is(err, sql.ErrNoRows) {
		return Instruction{}, ErrQRBindingNotFound
	}
	if err != nil {
		return Instruction{}, err
	}
	var binding qrBindingRequest
	if json.Unmarshal(payload, &binding) != nil {
		return Instruction{}, ErrIdempotencyConflict
	}
	canonicalPayload, err := json.Marshal(binding)
	if err != nil {
		return Instruction{}, err
	}
	digest := sha256.Sum256(canonicalPayload)
	if hex.EncodeToString(digest[:]) != requestDigest || binding.ProtocolVersion != "p22-qr-v1" || binding.TransferID != transferID || binding.SourceParticipantID != sourceParticipantID || storedSourceParticipant != sourceParticipantID || binding.SourceAccountID != storedSourceAccount || binding.IdempotencyKey != idempotencyKey || binding.DestinationParticipantID == uuid.Nil || binding.DestinationParticipantID == sourceParticipantID || binding.DestinationAccountID == uuid.Nil || binding.ClearingAccountID == uuid.Nil || binding.SourceAccountID == binding.ClearingAccountID || binding.DestinationAccountID == binding.ClearingAccountID || binding.AmountMinor <= 0 || binding.Currency != "USD" || !fingerprintPattern.MatchString(binding.PaymentFingerprint) || binding.CorrelationID == uuid.Nil {
		return Instruction{}, ErrIdempotencyConflict
	}
	// The claim was normalized and persisted when it was bound. Materialization
	// must consume that immutable identity, not re-resolve mutable configuration.

	var linkedVersion, linkedFingerprint, linkedDigest string
	var linkedParticipant, linkedAccount uuid.UUID
	err = tx.QueryRowContext(ctx, `SELECT protocol_version,source_participant_id,source_account_id,payment_fingerprint,claim_digest FROM qr_instruction_link WHERE transfer_id=$1 FOR UPDATE`, transferID).Scan(&linkedVersion, &linkedParticipant, &linkedAccount, &linkedFingerprint, &linkedDigest)
	if err == nil {
		existing, readErr := getInstructionTx(ctx, tx, transferID)
		if readErr != nil {
			return Instruction{}, readErr
		}
		if linkedVersion != binding.ProtocolVersion || linkedParticipant != sourceParticipantID || linkedAccount != binding.SourceAccountID || linkedFingerprint != binding.PaymentFingerprint || linkedDigest != requestDigest || !sameQRInstruction(existing, qrInstructionFromBinding(binding)) {
			return Instruction{}, ErrIdempotencyConflict
		}
		if err := tx.Commit(); err != nil {
			return Instruction{}, err
		}
		return existing, nil
	}
	if !errors.Is(err, sql.ErrNoRows) {
		return Instruction{}, err
	}
	var preexistingTransfer uuid.UUID
	err = tx.QueryRowContext(ctx, `SELECT transfer_id FROM transfer_instruction WHERE transfer_id=$1 FOR UPDATE`, transferID).Scan(&preexistingTransfer)
	if err == nil {
		return Instruction{}, ErrIdempotencyConflict
	}
	if !errors.Is(err, sql.ErrNoRows) {
		return Instruction{}, err
	}

	expected := qrInstructionFromBinding(binding)
	created, err := s.CreateTx(ctx, tx, expected)
	if err != nil {
		return Instruction{}, err
	}
	if !sameQRInstruction(created, expected) {
		return Instruction{}, ErrIdempotencyConflict
	}
	if _, err := tx.ExecContext(ctx, `INSERT INTO qr_instruction_link (transfer_id,protocol_version,source_participant_id,source_account_id,payment_fingerprint,claim_digest) VALUES ($1,$2,$3,$4,$5,$6)`, transferID, binding.ProtocolVersion, sourceParticipantID, binding.SourceAccountID, binding.PaymentFingerprint, requestDigest); err != nil {
		return Instruction{}, err
	}
	if err := tx.Commit(); err != nil {
		return Instruction{}, err
	}
	return created, nil
}

func qrInstructionFromBinding(binding qrBindingRequest) Instruction {
	return Instruction{
		TransferID:               binding.TransferID,
		IdempotencyKey:           binding.IdempotencyKey,
		RequestHash:              RequestHashWithAccounts(binding.SourceParticipantID, &binding.DestinationParticipantID, &binding.DestinationAccountID, &binding.ClearingAccountID, binding.AmountMinor, binding.Currency),
		SourceParticipantID:      binding.SourceParticipantID,
		DestinationParticipantID: &binding.DestinationParticipantID,
		DestinationAccountID:     &binding.DestinationAccountID,
		ClearingAccountID:        &binding.ClearingAccountID,
		AmountMinor:              binding.AmountMinor,
		Currency:                 binding.Currency,
		State:                    transfer.Created,
		SchemaVersion:            1,
		CorrelationID:            binding.CorrelationID,
	}
}

func sameQRInstruction(existing, expected Instruction) bool {
	return existing.TransferID == expected.TransferID && existing.IdempotencyKey == expected.IdempotencyKey && existing.SourceParticipantID == expected.SourceParticipantID && sameRequest(existing, expected) && existing.CorrelationID == expected.CorrelationID && existing.RequestHash == expected.RequestHash
}

func getInstructionTx(ctx context.Context, tx *sql.Tx, transferID uuid.UUID) (Instruction, error) {
	var result Instruction
	err := tx.QueryRowContext(ctx, `SELECT transfer_id,idempotency_key,request_hash,source_participant_id,destination_participant_id,destination_account_id,clearing_account_id,amount_minor,currency,state,schema_version,correlation_id,causation_id FROM transfer_instruction WHERE transfer_id=$1 FOR UPDATE`, transferID).Scan(&result.TransferID, &result.IdempotencyKey, &result.RequestHash, &result.SourceParticipantID, &result.DestinationParticipantID, &result.DestinationAccountID, &result.ClearingAccountID, &result.AmountMinor, &result.Currency, &result.State, &result.SchemaVersion, &result.CorrelationID, &result.CausationID)
	return result, err
}
