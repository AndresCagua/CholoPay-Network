package instruction

import (
	"bytes"
	"crypto/sha256"
	"crypto/subtle"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"regexp"
	"strings"
	"time"

	"github.com/google/uuid"
)

// A binding is only a durable claim from an authenticated participant. It is
// not an instruction, a reservation, or evidence of settlement or capture.
type qrBindingRequest struct {
	ProtocolVersion          string     `json:"protocol_version"`
	TransferID               uuid.UUID  `json:"transfer_id"`
	IdempotencyKey           string     `json:"idempotency_key"`
	SourceParticipantID      uuid.UUID  `json:"source_participant_id"`
	DestinationParticipantID uuid.UUID  `json:"destination_participant_id"`
	SourceAccountID          uuid.UUID  `json:"source_account_id"`
	DestinationAccountID     uuid.UUID  `json:"destination_account_id"`
	ClearingAccountID        uuid.UUID  `json:"clearing_account_id"`
	AmountMinor              int64      `json:"amount_minor"`
	Currency                 string     `json:"currency"`
	PaymentFingerprint       string     `json:"payment_fingerprint"`
	CorrelationID            uuid.UUID  `json:"correlation_id"`
	QRKind                   string     `json:"qr_kind,omitempty"`
	QRPayloadHash            string     `json:"qr_payload_hash,omitempty"`
	QRPayloadID              *uuid.UUID `json:"qr_payload_id,omitempty"`
	QRKeyID                  *uuid.UUID `json:"qr_key_id,omitempty"`
	QRExpiresAt              *time.Time `json:"qr_expires_at,omitempty"`
	QRReference              string     `json:"qr_reference,omitempty"`
}

var fingerprintPattern = regexp.MustCompile(`^[0-9a-f]{64}$`)

var errQRReceiverClearingConfig = errors.New("configuración de clearing QR ausente o inválida")

// resolveQRReceiverClearingAccount is deliberately operator-configured. The
// payer must never be allowed to choose the receiver's local clearing account.
func resolveQRReceiverClearingAccount(destination, caller uuid.UUID) (uuid.UUID, error) {
	var configured map[string]string
	if os.Getenv("QR_RECEIVER_CLEARING_ACCOUNT_IDS") == "" || json.Unmarshal([]byte(os.Getenv("QR_RECEIVER_CLEARING_ACCOUNT_IDS")), &configured) != nil || len(configured) == 0 {
		return uuid.Nil, errQRReceiverClearingConfig
	}
	value, ok := configured[destination.String()]
	if !ok {
		return uuid.Nil, errQRReceiverClearingConfig
	}
	resolved, err := uuid.Parse(value)
	if err != nil || resolved == uuid.Nil || resolved.String() != value {
		return uuid.Nil, errQRReceiverClearingConfig
	}
	if caller != uuid.Nil && caller != resolved {
		return uuid.Nil, errQRReceiverClearingConfig
	}
	return resolved, nil
}

func qrParticipantAuthorized(r *http.Request, participant uuid.UUID) bool {
	var tokens map[string]string
	if json.Unmarshal([]byte(os.Getenv("QR_INSTRUCTION_PARTICIPANT_TOKENS")), &tokens) != nil || len(tokens) == 0 {
		return false
	}
	seen := make(map[string]bool, len(tokens))
	for id, token := range tokens {
		parsed, err := uuid.Parse(id)
		if err != nil || parsed.String() != id || parsed == uuid.Nil || len(token) < 16 || seen[token] {
			return false
		}
		seen[token] = true
	}
	expected := tokens[participant.String()]
	header := r.Header.Get("Authorization")
	if expected == "" || !strings.HasPrefix(header, "Bearer ") {
		return false
	}
	provided := strings.TrimPrefix(header, "Bearer ")
	return subtle.ConstantTimeCompare([]byte(expected), []byte(provided)) == 1
}

func qrBindingDigest(request qrBindingRequest) string {
	value := fmt.Sprintf("%s|%s|%s|%s|%s|%s|%s|%s|%d|%s|%s|%s|%s|%s|%s|%s|%s", request.ProtocolVersion, request.TransferID, request.IdempotencyKey, request.SourceParticipantID, request.DestinationParticipantID, request.SourceAccountID, request.DestinationAccountID, request.ClearingAccountID, request.AmountMinor, request.Currency, request.PaymentFingerprint, request.CorrelationID, request.QRKind, request.QRPayloadHash, uuidString(request.QRPayloadID), uuidString(request.QRKeyID), timeString(request.QRExpiresAt)+"|"+request.QRReference)
	digest := sha256.Sum256([]byte(value))
	return hex.EncodeToString(digest[:])
}

// QRBindingDigestFromJSON recomputes the protocol digest from the durable claim
// payload using the same typed representation used when the claim was stored.
func QRBindingDigestFromJSON(payload []byte) (string, error) {
	var request qrBindingRequest
	decoder := json.NewDecoder(bytes.NewReader(payload))
	decoder.DisallowUnknownFields()
	if err := decoder.Decode(&request); err != nil {
		return "", err
	}
	if err := decoder.Decode(&struct{}{}); err != io.EOF {
		if err == nil {
			return "", errors.New("QR binding payload contains multiple values")
		}
		return "", err
	}
	return qrBindingDigest(request), nil
}

// QRBindingDigestMatches accepts both the current field-delimited digest and
// the JSON digest used by immutable claims written before the protocol update.
// The legacy form is read-compatible only; new claims always use the current
// canonical digest.
func QRBindingDigestMatches(payload []byte, digest string) (bool, error) {
	current, err := QRBindingDigestFromJSON(payload)
	if err != nil {
		return false, err
	}
	if digest == current {
		return true, nil
	}
	var request qrBindingRequest
	if err := json.Unmarshal(payload, &request); err != nil {
		return false, err
	}
	legacyPayload, err := json.Marshal(request)
	if err != nil {
		return false, err
	}
	legacy := sha256.Sum256(legacyPayload)
	return digest == hex.EncodeToString(legacy[:]), nil
}
func uuidString(value *uuid.UUID) string {
	if value == nil {
		return ""
	}
	return value.String()
}
func timeString(value *time.Time) string {
	if value == nil {
		return ""
	}
	return value.UTC().Format(time.RFC3339Nano)
}

func (h *Handler) createQRBinding(w http.ResponseWriter, r *http.Request) {
	body, err := io.ReadAll(io.LimitReader(r.Body, 16385))
	if err != nil || len(body) > 16384 {
		http.Error(w, "solicitud inválida", http.StatusBadRequest)
		return
	}
	var request qrBindingRequest
	decoder := json.NewDecoder(bytes.NewReader(body))
	decoder.DisallowUnknownFields()
	if decoder.Decode(&request) != nil || decoder.Decode(&struct{}{}) != io.EOF {
		http.Error(w, "solicitud inválida", http.StatusBadRequest)
		return
	}
	if !qrParticipantAuthorized(r, request.SourceParticipantID) {
		http.Error(w, "autenticación requerida", http.StatusUnauthorized)
		return
	}
	if request.ProtocolVersion != "p22-qr-v1" || request.TransferID == uuid.Nil || request.SourceParticipantID == uuid.Nil || request.DestinationParticipantID == uuid.Nil || request.SourceParticipantID == request.DestinationParticipantID || request.SourceAccountID == uuid.Nil || request.DestinationAccountID == uuid.Nil || (request.ClearingAccountID != uuid.Nil && request.DestinationAccountID == request.ClearingAccountID) || request.CorrelationID == uuid.Nil || request.AmountMinor <= 0 || request.Currency != "USD" || len(request.IdempotencyKey) == 0 || len(request.IdempotencyKey) > 160 || strings.TrimSpace(request.IdempotencyKey) != request.IdempotencyKey || !fingerprintPattern.MatchString(request.PaymentFingerprint) || (request.QRKind != "" && request.QRKind != "STATIC" && request.QRKind != "DYNAMIC") || (request.QRPayloadHash != "" && !fingerprintPattern.MatchString(request.QRPayloadHash)) || (request.QRKind != "" && (request.QRPayloadHash == "" || request.QRKeyID == nil)) || (request.QRKind == "DYNAMIC" && (request.QRPayloadID == nil || request.QRExpiresAt == nil || request.QRReference == "")) || (request.QRPayloadID != nil && *request.QRPayloadID == uuid.Nil) || (request.QRKeyID != nil && *request.QRKeyID == uuid.Nil) || (request.QRExpiresAt != nil && request.QRExpiresAt.IsZero()) {
		http.Error(w, "vínculo QR inválido", http.StatusBadRequest)
		return
	}
	if h.store == nil || h.store.db == nil {
		http.Error(w, "almacenamiento no disponible", http.StatusServiceUnavailable)
		return
	}
	tx, err := h.store.db.BeginTx(r.Context(), nil)
	if err != nil {
		http.Error(w, "no se pudo guardar el vínculo", http.StatusServiceUnavailable)
		return
	}
	defer tx.Rollback()
	if _, err := tx.ExecContext(r.Context(), `SELECT pg_advisory_xact_lock(hashtext($1))`, "qr-instruction-link:"+request.TransferID.String()); err != nil {
		http.Error(w, "no se pudo guardar el vínculo", http.StatusServiceUnavailable)
		return
	}
	// Replay uses the durable claim identity before consulting mutable operator
	// configuration. This keeps an existing QR link usable after a map change.
	var storedPayload []byte
	if err := tx.QueryRowContext(r.Context(), `SELECT request_payload FROM qr_source_binding WHERE transfer_id=$1 FOR UPDATE`, request.TransferID).Scan(&storedPayload); err == nil {
		var storedRequest qrBindingRequest
		if json.Unmarshal(storedPayload, &storedRequest) != nil || (request.ClearingAccountID != uuid.Nil && request.ClearingAccountID != storedRequest.ClearingAccountID) {
			http.Error(w, "conflicto de vínculo", http.StatusConflict)
			return
		}
		request.ClearingAccountID = storedRequest.ClearingAccountID
		if qrBindingDigest(request) != qrBindingDigest(storedRequest) || request.TransferID != storedRequest.TransferID || request.IdempotencyKey != storedRequest.IdempotencyKey || request.SourceParticipantID != storedRequest.SourceParticipantID || request.SourceAccountID != storedRequest.SourceAccountID {
			http.Error(w, "conflicto de vínculo", http.StatusConflict)
			return
		}
		if err := tx.Commit(); err != nil {
			http.Error(w, "no se pudo guardar el vínculo", http.StatusServiceUnavailable)
			return
		}
		writeJSON(w, http.StatusAccepted, map[string]any{"transfer_id": request.TransferID, "state": "BINDING_RECORDED"})
		return
	} else if !errors.Is(err, sql.ErrNoRows) {
		http.Error(w, "no se pudo consultar el vínculo", http.StatusServiceUnavailable)
		return
	}
	resolvedClearing, resolveErr := resolveQRReceiverClearingAccount(request.DestinationParticipantID, request.ClearingAccountID)
	if resolveErr != nil || resolvedClearing == request.SourceAccountID || resolvedClearing == request.DestinationAccountID {
		http.Error(w, "configuración de clearing QR no disponible o no coincide", http.StatusServiceUnavailable)
		return
	}
	// Normalize the operator-owned receiver clearing identity before it becomes
	// part of the durable claim, digest, or replay identity.
	request.ClearingAccountID = resolvedClearing
	payload, err := json.Marshal(request)
	if err != nil {
		http.Error(w, "solicitud inválida", http.StatusBadRequest)
		return
	}
	hash := qrBindingDigest(request)
	var deliveryTable sql.NullString
	if err := tx.QueryRowContext(r.Context(), `SELECT to_regclass('settlement_delivery')`).Scan(&deliveryTable); err != nil {
		http.Error(w, "no se pudo consultar el vínculo", http.StatusServiceUnavailable)
		return
	}
	if deliveryTable.Valid {
		var deliveries int
		if err := tx.QueryRowContext(r.Context(), `SELECT count(*) FROM settlement_delivery WHERE transfer_id=$1`, request.TransferID).Scan(&deliveries); err != nil {
			http.Error(w, "no se pudo consultar el vínculo", http.StatusServiceUnavailable)
			return
		}
		if deliveries > 0 {
			http.Error(w, "conflicto de vínculo", http.StatusConflict)
			return
		}
	}
	if _, err = tx.ExecContext(r.Context(), `INSERT INTO qr_source_binding (transfer_id,idempotency_key,source_participant_id,source_account_id,request_digest,request_payload) VALUES ($1,$2,$3,$4,$5,$6::jsonb) ON CONFLICT DO NOTHING`, request.TransferID, request.IdempotencyKey, request.SourceParticipantID, request.SourceAccountID, hash, string(payload)); err != nil {
		http.Error(w, "no se pudo guardar el vínculo", http.StatusServiceUnavailable)
		return
	}
	var storedID uuid.UUID
	var storedHash string
	err = tx.QueryRowContext(r.Context(), `SELECT transfer_id,request_digest FROM qr_source_binding WHERE idempotency_key=$1`, request.IdempotencyKey).Scan(&storedID, &storedHash)
	if errors.Is(err, sql.ErrNoRows) || (err == nil && (storedID != request.TransferID || storedHash != hash)) {
		http.Error(w, "conflicto de vínculo", http.StatusConflict)
		return
	}
	if err != nil {
		http.Error(w, "no se pudo consultar el vínculo", http.StatusServiceUnavailable)
		return
	}
	if err := tx.Commit(); err != nil {
		http.Error(w, "no se pudo guardar el vínculo", http.StatusServiceUnavailable)
		return
	}
	writeJSON(w, http.StatusAccepted, map[string]any{"transfer_id": request.TransferID, "state": "BINDING_RECORDED"})
}
