package instruction

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"strings"
	"time"

	"github.com/cholopay/network/internal/transfer"
	"github.com/google/uuid"
)

var (
	ErrQRTerminalConflict = errors.New("la decisión terminal QR entra en conflicto")
	ErrQRTerminalTooLate  = errors.New("la decisión terminal QR solo puede aplicarse antes de READY_FOR_SETTLEMENT")
)

type qrTerminalRequest struct {
	TransferID             uuid.UUID      `json:"transfer_id"`
	SourceParticipantID    uuid.UUID      `json:"source_participant_id"`
	OwnerParticipantID     uuid.UUID      `json:"owner_participant_id"`
	Decision               transfer.State `json:"decision"`
	DecisionID             uuid.UUID      `json:"decision_id"`
	AuthorizationReference string         `json:"authorization_reference"`
}

type qrTerminalEvidence struct {
	TransferID             uuid.UUID
	ProtocolVersion        string
	SourceParticipantID    uuid.UUID
	SourceAccountID        uuid.UUID
	PaymentFingerprint     string
	ClaimDigest            string
	InstructionRequestHash string
	Decision               transfer.State
	DecisionID             uuid.UUID
	AuthorizationReference string
	DecisionSource         string
}

func (h *Handler) recordQRTerminal(w http.ResponseWriter, r *http.Request) {
	h.recordQRTerminalDecision(w, r, false)
}

func (h *Handler) recordQROwnerTerminal(w http.ResponseWriter, r *http.Request) {
	h.recordQRTerminalDecision(w, r, true)
}

func (h *Handler) recordQRTerminalDecision(w http.ResponseWriter, r *http.Request, ownerDecision bool) {
	body, err := io.ReadAll(io.LimitReader(r.Body, 16385))
	if err != nil || len(body) > 16384 {
		http.Error(w, "solicitud inválida", http.StatusBadRequest)
		return
	}
	var request qrTerminalRequest
	decoder := json.NewDecoder(strings.NewReader(string(body)))
	decoder.DisallowUnknownFields()
	if decoder.Decode(&request) != nil || decoder.Decode(&struct{}{}) != io.EOF || request.TransferID == uuid.Nil || request.DecisionID == uuid.Nil || request.Decision != transfer.Rejected || strings.TrimSpace(request.AuthorizationReference) == "" || len(request.AuthorizationReference) > 256 || strings.TrimSpace(request.AuthorizationReference) != request.AuthorizationReference {
		http.Error(w, "solicitud inválida", http.StatusBadRequest)
		return
	}
	authorizedParticipant := request.SourceParticipantID
	if ownerDecision {
		if request.OwnerParticipantID == uuid.Nil || request.SourceParticipantID != uuid.Nil {
			http.Error(w, "solicitud inválida", http.StatusBadRequest)
			return
		}
		authorizedParticipant = request.OwnerParticipantID
	} else if request.SourceParticipantID == uuid.Nil || request.OwnerParticipantID != uuid.Nil {
		http.Error(w, "solicitud inválida", http.StatusBadRequest)
		return
	}
	if !qrParticipantAuthorized(r, authorizedParticipant) {
		http.Error(w, "autenticación requerida", http.StatusUnauthorized)
		return
	}
	if h.store == nil || h.store.db == nil {
		http.Error(w, "almacenamiento no disponible", http.StatusServiceUnavailable)
		return
	}
	var evidence qrTerminalEvidence
	var replay bool
	if ownerDecision {
		evidence, replay, err = h.store.RecordQROwnerTerminal(r.Context(), request)
	} else {
		evidence, replay, err = h.store.RecordQRTerminal(r.Context(), request)
	}
	switch {
	case errors.Is(err, ErrQRBindingNotFound):
		http.Error(w, "instrucción o vínculo QR no encontrado", http.StatusNotFound)
	case errors.Is(err, ErrQRTerminalTooLate):
		http.Error(w, err.Error(), http.StatusConflict)
	case errors.Is(err, ErrQRTerminalConflict):
		http.Error(w, err.Error(), http.StatusConflict)
	case err != nil:
		http.Error(w, "no se pudo registrar la decisión terminal QR", http.StatusInternalServerError)
	default:
		status := http.StatusAccepted
		if replay {
			status = http.StatusOK
		}
		writeJSON(w, status, map[string]any{"transfer_id": evidence.TransferID, "decision": evidence.Decision, "decision_source": evidence.DecisionSource, "customer_authorization": "NOT_VERIFIED", "funds_release": "NOT_PERFORMED", "payer_capture": "NOT_PROVEN", "decision_id": evidence.DecisionID})
	}
}

func (s *Store) RecordQRTerminal(ctx context.Context, request qrTerminalRequest) (qrTerminalEvidence, bool, error) {
	return s.recordQRTerminal(ctx, request, "NETWORK_ON_REQUEST")
}

func (s *Store) RecordQROwnerTerminal(ctx context.Context, request qrTerminalRequest) (qrTerminalEvidence, bool, error) {
	return s.recordQRTerminal(ctx, request, "QR_OWNER_EXPIRY")
}

func (s *Store) recordQRTerminal(ctx context.Context, request qrTerminalRequest, decisionSource string) (qrTerminalEvidence, bool, error) {
	ownerDecision := decisionSource == "QR_OWNER_EXPIRY"
	if request.Decision != transfer.Rejected || request.DecisionID == uuid.Nil || strings.TrimSpace(request.AuthorizationReference) == "" || (ownerDecision && (request.OwnerParticipantID == uuid.Nil || request.SourceParticipantID != uuid.Nil)) || (!ownerDecision && (request.SourceParticipantID == uuid.Nil || request.OwnerParticipantID != uuid.Nil)) {
		return qrTerminalEvidence{}, false, ErrQRTerminalConflict
	}
	tx, err := s.db.BeginTx(ctx, nil)
	if err != nil {
		return qrTerminalEvidence{}, false, err
	}
	defer tx.Rollback()
	if _, err := tx.ExecContext(ctx, `SELECT pg_advisory_xact_lock(hashtext($1))`, "qr-instruction-link:"+request.TransferID.String()); err != nil {
		return qrTerminalEvidence{}, false, err
	}
	var link qrTerminalEvidence
	var bindingPayload []byte
	var storedClaimDigest string
	if err := tx.QueryRowContext(ctx, `SELECT l.protocol_version,l.source_participant_id,l.source_account_id,l.payment_fingerprint,l.claim_digest,btrim(b.request_digest::text),b.request_payload FROM qr_instruction_link l JOIN qr_source_binding b ON b.transfer_id=l.transfer_id WHERE l.transfer_id=$1 FOR UPDATE OF l,b`, request.TransferID).Scan(&link.ProtocolVersion, &link.SourceParticipantID, &link.SourceAccountID, &link.PaymentFingerprint, &link.ClaimDigest, &storedClaimDigest, &bindingPayload); err != nil {
		if errors.Is(err, sql.ErrNoRows) {
			return qrTerminalEvidence{}, false, ErrQRBindingNotFound
		}
		return qrTerminalEvidence{}, false, err
	}
	var binding qrBindingRequest
	if json.Unmarshal(bindingPayload, &binding) != nil || storedClaimDigest != link.ClaimDigest {
		return qrTerminalEvidence{}, false, ErrQRTerminalConflict
	}
	digestMatches, digestErr := QRBindingDigestMatches(bindingPayload, storedClaimDigest)
	if digestErr != nil || !digestMatches {
		return qrTerminalEvidence{}, false, ErrQRTerminalConflict
	}
	var current transfer.State
	var instructionHash string
	var instructionSource, instructionDestination, instructionDestinationAccount, instructionClearing, instructionCorrelation uuid.UUID
	var instructionAmount int64
	var instructionCurrency string
	if err := tx.QueryRowContext(ctx, `SELECT state,request_hash,source_participant_id,destination_participant_id,destination_account_id,clearing_account_id,amount_minor,currency,correlation_id FROM transfer_instruction WHERE transfer_id=$1 FOR UPDATE`, request.TransferID).Scan(&current, &instructionHash, &instructionSource, &instructionDestination, &instructionDestinationAccount, &instructionClearing, &instructionAmount, &instructionCurrency, &instructionCorrelation); errors.Is(err, sql.ErrNoRows) {
		return qrTerminalEvidence{}, false, ErrQRBindingNotFound
	} else if err != nil {
		return qrTerminalEvidence{}, false, err
	}
	var evidence qrTerminalEvidence
	var decision string
	err = tx.QueryRowContext(ctx, `SELECT transfer_id,protocol_version,source_participant_id,source_account_id,btrim(payment_fingerprint::text),btrim(claim_digest::text),btrim(instruction_request_hash::text),decision,decision_source,decision_id,authorization_reference FROM qr_terminal_evidence WHERE transfer_id=$1 FOR UPDATE`, request.TransferID).Scan(&evidence.TransferID, &evidence.ProtocolVersion, &evidence.SourceParticipantID, &evidence.SourceAccountID, &evidence.PaymentFingerprint, &evidence.ClaimDigest, &evidence.InstructionRequestHash, &decision, &evidence.DecisionSource, &evidence.DecisionID, &evidence.AuthorizationReference)
	if err == nil {
		evidence.Decision = transfer.State(decision)
		if evidence.DecisionSource != decisionSource || evidence.Decision != request.Decision || evidence.DecisionID != request.DecisionID || evidence.AuthorizationReference != request.AuthorizationReference || (!ownerDecision && evidence.SourceParticipantID != request.SourceParticipantID) || (ownerDecision && (request.OwnerParticipantID != instructionDestination || evidence.SourceParticipantID != instructionSource)) {
			return qrTerminalEvidence{}, false, ErrQRTerminalConflict
		}
		if err := tx.Commit(); err != nil {
			return qrTerminalEvidence{}, false, err
		}
		return evidence, true, nil
	}
	if !errors.Is(err, sql.ErrNoRows) {
		return qrTerminalEvidence{}, false, err
	}
	if ownerDecision {
		if current != transfer.Created && current != transfer.Validating {
			return qrTerminalEvidence{}, false, ErrQRTerminalTooLate
		}
	} else if current != transfer.Created && current != transfer.Validating && current != transfer.FundsReserved {
		return qrTerminalEvidence{}, false, ErrQRTerminalTooLate
	}
	authorizedBinding := binding.SourceParticipantID == request.SourceParticipantID && link.SourceParticipantID == request.SourceParticipantID && instructionSource == request.SourceParticipantID
	if ownerDecision {
		authorizedBinding = request.OwnerParticipantID == binding.DestinationParticipantID && request.OwnerParticipantID == instructionDestination && binding.SourceParticipantID == link.SourceParticipantID && instructionSource == link.SourceParticipantID
	}
	if binding.ProtocolVersion != "p22-qr-v1" || binding.TransferID != request.TransferID || !authorizedBinding || binding.SourceAccountID != link.SourceAccountID || binding.PaymentFingerprint != link.PaymentFingerprint || binding.DestinationParticipantID != instructionDestination || binding.DestinationAccountID != instructionDestinationAccount || binding.ClearingAccountID != instructionClearing || binding.AmountMinor != instructionAmount || binding.Currency != instructionCurrency || binding.CorrelationID != instructionCorrelation || instructionHash == "" {
		return qrTerminalEvidence{}, false, ErrQRTerminalConflict
	}
	if ownerDecision && (binding.QRKind != "DYNAMIC" || binding.QRPayloadID == nil || binding.QRKeyID == nil || binding.QRExpiresAt == nil || binding.QRExpiresAt.After(time.Now().UTC())) {
		return qrTerminalEvidence{}, false, ErrQRTerminalConflict
	}
	var decisionTransfer uuid.UUID
	if err := tx.QueryRowContext(ctx, `SELECT transfer_id FROM qr_terminal_evidence WHERE decision_id=$1`, request.DecisionID).Scan(&decisionTransfer); err == nil && decisionTransfer != request.TransferID {
		return qrTerminalEvidence{}, false, ErrQRTerminalConflict
	} else if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return qrTerminalEvidence{}, false, err
	}
	if _, err := tx.ExecContext(ctx, `INSERT INTO qr_terminal_evidence (transfer_id,protocol_version,source_participant_id,source_account_id,payment_fingerprint,claim_digest,instruction_request_hash,decision,decision_source,decision_id,authorization_reference) VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11)`, request.TransferID, link.ProtocolVersion, link.SourceParticipantID, link.SourceAccountID, link.PaymentFingerprint, link.ClaimDigest, instructionHash, request.Decision, decisionSource, request.DecisionID, request.AuthorizationReference); err != nil {
		return qrTerminalEvidence{}, false, err
	}
	if _, err := tx.ExecContext(ctx, `UPDATE transfer_instruction SET state=$1,updated_at=CURRENT_TIMESTAMP WHERE transfer_id=$2`, request.Decision, request.TransferID); err != nil {
		return qrTerminalEvidence{}, false, err
	}
	if err := tx.Commit(); err != nil {
		return qrTerminalEvidence{}, false, err
	}
	return qrTerminalEvidence{TransferID: request.TransferID, ProtocolVersion: link.ProtocolVersion, SourceParticipantID: link.SourceParticipantID, SourceAccountID: link.SourceAccountID, PaymentFingerprint: link.PaymentFingerprint, ClaimDigest: link.ClaimDigest, InstructionRequestHash: instructionHash, Decision: request.Decision, DecisionSource: decisionSource, DecisionID: request.DecisionID, AuthorizationReference: request.AuthorizationReference}, false, nil
}
