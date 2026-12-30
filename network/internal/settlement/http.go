package settlement

import (
	"crypto/subtle"
	"database/sql"
	"encoding/json"
	"errors"
	"github.com/cholopay/network/internal/instruction"
	"github.com/google/uuid"
	"io"
	"net/http"
	"os"
	"strconv"
	"strings"
	"time"
)

type Handler struct{ store *Store }

func NewHandler(store *Store) *Handler { return &Handler{store: store} }

type settleRequest struct {
	TransferID               uuid.UUID `json:"transfer_id"`
	SourceParticipantID      uuid.UUID `json:"source_participant_id"`
	DestinationParticipantID uuid.UUID `json:"destination_participant_id"`
	AmountMinor              int64     `json:"amount_minor"`
	IdempotencyKey           string    `json:"idempotency_key"`
	CorrelationID            uuid.UUID `json:"correlation_id"`
	DestinationAccountID     uuid.UUID `json:"destination_account_id"`
	ClearingAccountID        uuid.UUID `json:"clearing_account_id"`
}

type settleResponse struct {
	TransferID uuid.UUID `json:"transfer_id"`
	State      string    `json:"state"`
	JournalID  uuid.UUID `json:"journal_id"`
}

type operatorAccountRequest struct {
	ParticipantID       uuid.UUID `json:"participant_id"`
	OpeningBalanceMinor int64     `json:"opening_balance_minor"`
	Currency            string    `json:"currency"`
	Reason              string    `json:"reason"`
}

type operatorFundingRequest struct {
	AmountMinor int64  `json:"amount_minor"`
	Currency    string `json:"currency"`
	Reason      string `json:"reason"`
}

type operatorAccountResponse struct {
	OperationID      uuid.UUID `json:"funding_operation_id,omitempty"`
	FundingJournalID uuid.UUID `json:"funding_journal_id,omitempty"`
	ParticipantID    uuid.UUID `json:"participant_id"`
	BalanceMinor     int64     `json:"balance_minor"`
	Currency         string    `json:"currency"`
	Status           string    `json:"status"`
	CreatedAt        string    `json:"created_at,omitempty"`
	UpdatedAt        string    `json:"updated_at,omitempty"`
}

func (h *Handler) Register(mux *http.ServeMux) {
	mux.HandleFunc("POST /internal/v1/settlements", h.create)
	mux.HandleFunc("GET /internal/v1/settlements/{transfer_id}/evidence", h.getQRSettlementEvidence)
	mux.HandleFunc("POST /internal/v1/settlements/{transfer_id}/capture-evidence", h.recordQRCaptureEvidence)
	mux.HandleFunc("POST /internal/v1/operator/settlement-accounts", h.createOperatorAccount)
	mux.HandleFunc("POST /internal/v1/operator/settlement-accounts/{participant_id}/funding", h.fundOperatorAccount)
	mux.HandleFunc("GET /internal/v1/operator/settlement-accounts/{participant_id}", h.getOperatorAccount)
	mux.HandleFunc("GET /internal/v1/operator/participants/{participant_id}/settlement-history", h.getSettlementHistory)
	mux.HandleFunc("GET /internal/v1/operator/settlement-deliveries/incidents", h.listOperatorIncidents)
	mux.HandleFunc("GET /internal/v1/operator/settlement-deliveries/{id}/actions", h.getOperatorActions)
	mux.HandleFunc("POST /internal/v1/settlement-deliveries/{id}/replay", h.replay)
}

type qrSettlementEvidence struct {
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
	EvidenceHash             string    `json:"evidence_hash"`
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
}

func (h *Handler) recordQRCaptureEvidence(w http.ResponseWriter, r *http.Request) {
	transferID, err := uuid.Parse(r.PathValue("transfer_id"))
	if err != nil || transferID == uuid.Nil {
		http.Error(w, "transfer_id inválido", http.StatusBadRequest)
		return
	}
	var request qrCaptureEvidenceRequest
	decoder := json.NewDecoder(r.Body)
	decoder.DisallowUnknownFields()
	if decoder.Decode(&request) != nil || request.TransferID != transferID || request.ProtocolVersion != "p22-qr-v1" || request.SourceParticipantID == uuid.Nil || request.SourceAccountID == uuid.Nil || request.DestinationParticipantID == uuid.Nil || request.DestinationAccountID == uuid.Nil || request.ClearingAccountID == uuid.Nil || request.AmountMinor <= 0 || request.Currency != "USD" || !qrFingerprintPattern.MatchString(request.PaymentFingerprint) || !qrFingerprintPattern.MatchString(request.ClaimDigest) || !qrFingerprintPattern.MatchString(request.InstructionRequestHash) || request.CorrelationID == uuid.Nil || request.ReservationID == uuid.Nil || request.PayerBankJournalID == uuid.Nil || request.CaptureID == uuid.Nil {
		http.Error(w, "evidencia de captura inválida", http.StatusBadRequest)
		return
	}
	if !instruction.QRParticipantAuthorized(r, request.SourceParticipantID) {
		http.Error(w, "autenticación requerida", http.StatusUnauthorized)
		return
	}
	if h.store == nil || h.store.db == nil {
		http.Error(w, "evidencia no disponible", http.StatusServiceUnavailable)
		return
	}
	evidence, replay, err := h.store.RecordQRCapture(r.Context(), request)
	if errors.Is(err, ErrQRCaptureNotEligible) {
		http.Error(w, err.Error(), http.StatusConflict)
		return
	}
	if errors.Is(err, ErrQRCaptureConflict) {
		http.Error(w, err.Error(), http.StatusConflict)
		return
	}
	if err != nil {
		http.Error(w, "no se pudo persistir la evidencia de captura", http.StatusServiceUnavailable)
		return
	}
	status := http.StatusCreated
	if replay {
		status = http.StatusOK
	}
	writeJSON(w, status, evidence)
}

func (h *Handler) getQRSettlementEvidence(w http.ResponseWriter, r *http.Request) {
	transferID, err := uuid.Parse(r.PathValue("transfer_id"))
	if err != nil || transferID == uuid.Nil {
		http.Error(w, "transfer_id inválido", http.StatusBadRequest)
		return
	}
	participantID, ok := authenticatedQRParticipant(r)
	if !ok {
		http.Error(w, "autenticación requerida", http.StatusUnauthorized)
		return
	}
	if h.store == nil {
		http.Error(w, "evidencia no disponible", http.StatusServiceUnavailable)
		return
	}
	evidence, err := h.store.QRSettlementEvidence(r.Context(), transferID, participantID)
	if errors.Is(err, sql.ErrNoRows) {
		http.Error(w, "evidencia no encontrada", http.StatusNotFound)
		return
	}
	if err != nil {
		http.Error(w, "evidencia no disponible", http.StatusServiceUnavailable)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(evidence)
}

func authenticatedQRParticipant(r *http.Request) (uuid.UUID, bool) {
	var tokens map[string]string
	if json.Unmarshal([]byte(os.Getenv("QR_INSTRUCTION_PARTICIPANT_TOKENS")), &tokens) != nil || len(tokens) == 0 {
		return uuid.Nil, false
	}
	matched := uuid.Nil
	valid := 0
	for id := range tokens {
		participant, err := uuid.Parse(id)
		if err == nil && participant != uuid.Nil && instruction.QRParticipantAuthorized(r, participant) {
			matched = participant
			valid++
		}
	}
	return matched, valid == 1
}

func (h *Handler) createOperatorAccount(w http.ResponseWriter, r *http.Request) {
	if !authorizedReplayBearer(r) {
		http.Error(w, "autenticación requerida", http.StatusUnauthorized)
		return
	}
	var request operatorAccountRequest
	if json.NewDecoder(r.Body).Decode(&request) != nil {
		http.Error(w, "solicitud de fondeo inválida", http.StatusBadRequest)
		return
	}
	idempotencyKey := strings.TrimSpace(r.Header.Get("Idempotency-Key"))
	result, err := h.store.CreateOperatorAccount(r.Context(), OperatorAccountRequest{
		ParticipantID: request.ParticipantID, OpeningBalanceMinor: request.OpeningBalanceMinor,
		Currency: request.Currency, IdempotencyKey: idempotencyKey, Reason: request.Reason,
	})
	if err == ErrInvalidFunding {
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	}
	if err == ErrFundingIdempotencyConflict || err == ErrAccountExists {
		http.Error(w, err.Error(), http.StatusConflict)
		return
	}
	if err == ErrParticipantUnavailable {
		http.Error(w, err.Error(), http.StatusConflict)
		return
	}
	if err != nil {
		http.Error(w, "no se pudo crear la cuenta de liquidación", http.StatusServiceUnavailable)
		return
	}
	status := http.StatusCreated
	if result.Replayed {
		status = http.StatusOK
	}
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(operatorAccountResponse{OperationID: result.OperationID, FundingJournalID: result.FundingJournalID, ParticipantID: result.ParticipantID, BalanceMinor: result.BalanceMinor, Currency: result.Currency, Status: result.Status})
}

func (h *Handler) fundOperatorAccount(w http.ResponseWriter, r *http.Request) {
	if !authorizedReplayBearer(r) {
		http.Error(w, "autenticación requerida", http.StatusUnauthorized)
		return
	}
	if os.Getenv("SETTLEMENT_OPERATOR_FUNDING_ENABLED") != "true" {
		http.NotFound(w, r)
		return
	}
	if h.store == nil || h.store.db == nil {
		http.Error(w, "fondeo de liquidación no disponible", http.StatusServiceUnavailable)
		return
	}
	participantID, err := uuid.Parse(r.PathValue("participant_id"))
	if err != nil || participantID == uuid.Nil {
		http.Error(w, "participant_id inválido", http.StatusBadRequest)
		return
	}
	var request operatorFundingRequest
	decoder := json.NewDecoder(r.Body)
	decoder.DisallowUnknownFields()
	if decoder.Decode(&request) != nil || decoder.Decode(&struct{}{}) != io.EOF {
		http.Error(w, "solicitud de fondeo inválida", http.StatusBadRequest)
		return
	}
	idempotencyKey := strings.TrimSpace(r.Header.Get("Idempotency-Key"))
	result, err := h.store.FundOperatorAccount(r.Context(), OperatorFundingRequest{
		ParticipantID: participantID, AmountMinor: request.AmountMinor, Currency: request.Currency,
		IdempotencyKey: idempotencyKey, Reason: request.Reason,
	})
	switch {
	case err == ErrInvalidFunding:
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	case err == ErrFundingIdempotencyConflict || err == ErrParticipantUnavailable:
		http.Error(w, err.Error(), http.StatusConflict)
		return
	case err == ErrSettlementAccountNotFound:
		http.Error(w, err.Error(), http.StatusNotFound)
		return
	case err != nil:
		http.Error(w, "no se pudo fondear la cuenta de liquidación", http.StatusServiceUnavailable)
		return
	}
	status := http.StatusCreated
	if result.Replayed {
		status = http.StatusOK
	}
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(operatorAccountResponse{OperationID: result.OperationID, FundingJournalID: result.FundingJournalID,
		ParticipantID: result.ParticipantID, BalanceMinor: result.BalanceMinor, Currency: result.Currency, Status: result.Status})
}

func (h *Handler) getOperatorAccount(w http.ResponseWriter, r *http.Request) {
	if !authorizedReplayBearer(r) {
		http.Error(w, "autenticación requerida", http.StatusUnauthorized)
		return
	}
	participantID, err := uuid.Parse(r.PathValue("participant_id"))
	if err != nil {
		http.Error(w, "participant_id inválido", http.StatusBadRequest)
		return
	}
	account, err := h.store.SettlementAccount(r.Context(), participantID)
	if err == sql.ErrNoRows {
		http.Error(w, "la cuenta de liquidación no existe", http.StatusNotFound)
		return
	}
	if err != nil {
		http.Error(w, "la cuenta de liquidación no está disponible", http.StatusServiceUnavailable)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(operatorAccountResponse{
		ParticipantID: account.ParticipantID, BalanceMinor: account.BalanceMinor,
		Currency: account.Currency, Status: "ACTIVE",
		CreatedAt: account.CreatedAt.UTC().Format(time.RFC3339Nano),
		UpdatedAt: account.UpdatedAt.UTC().Format(time.RFC3339Nano),
	})
}

func (h *Handler) getSettlementHistory(w http.ResponseWriter, r *http.Request) {
	if !authorizedReplayBearer(r) {
		http.Error(w, "autenticación requerida", http.StatusUnauthorized)
		return
	}
	participantID, err := uuid.Parse(r.PathValue("participant_id"))
	if err != nil {
		http.Error(w, "participant_id inválido", http.StatusBadRequest)
		return
	}
	limit := 100
	if raw := r.URL.Query().Get("limit"); raw != "" {
		limit, err = strconv.Atoi(raw)
		if err != nil || limit < 1 || limit > 500 {
			http.Error(w, "limit inválido", http.StatusBadRequest)
			return
		}
	}
	entries, err := h.store.SettlementHistory(r.Context(), participantID, limit)
	if err == sql.ErrNoRows {
		http.Error(w, "la cuenta de liquidación no existe", http.StatusNotFound)
		return
	}
	if err != nil {
		http.Error(w, "el historial de liquidación no está disponible", http.StatusServiceUnavailable)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(map[string]any{"participant_id": participantID, "data": entries})
}

func (h *Handler) listOperatorIncidents(w http.ResponseWriter, r *http.Request) {
	if !authorizedReplayBearer(r) {
		http.Error(w, "autenticación requerida", http.StatusUnauthorized)
		return
	}
	incidents, err := h.store.ListOperatorIncidents(r.Context())
	if err != nil {
		http.Error(w, "las incidencias de entregas no están disponibles", http.StatusServiceUnavailable)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(map[string]any{"data": incidents})
}

func (h *Handler) getOperatorActions(w http.ResponseWriter, r *http.Request) {
	if !authorizedReplayBearer(r) {
		http.Error(w, "autenticación requerida", http.StatusUnauthorized)
		return
	}
	deliveryID, err := uuid.Parse(r.PathValue("id"))
	if err != nil {
		http.Error(w, "identificador de entrega inválido", http.StatusBadRequest)
		return
	}
	actions, err := h.store.ListOperatorActions(r.Context(), deliveryID)
	if err != nil {
		http.Error(w, "las acciones del operador no están disponibles", http.StatusServiceUnavailable)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	_ = json.NewEncoder(w).Encode(map[string]any{"delivery_id": deliveryID, "actions": actions})
}

func (h *Handler) replay(w http.ResponseWriter, r *http.Request) {
	if !authorizedReplayBearer(r) {
		http.Error(w, "autenticación requerida", http.StatusUnauthorized)
		return
	}
	deliveryID, err := uuid.Parse(r.PathValue("id"))
	if err != nil {
		http.Error(w, "identificador de entrega inválido", http.StatusBadRequest)
		return
	}
	delivery, err := h.store.ReplayDelivery(r.Context(), deliveryID)
	if err == sql.ErrNoRows {
		http.Error(w, "entrega no encontrada", http.StatusNotFound)
		return
	}
	if err == ErrDeliveryNotReplayable {
		http.Error(w, err.Error(), http.StatusConflict)
		return
	}
	if err != nil {
		http.Error(w, "falló el replay de la entrega", http.StatusInternalServerError)
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"delivery_id": delivery.DeliveryID, "event_id": delivery.EventID, "state": delivery.State, "attempt_count": delivery.AttemptCount})
}

func authorizedReplayBearer(r *http.Request) bool {
	expected := strings.TrimSpace(os.Getenv("OPERATOR_CONSOLE_TOKEN"))
	header := strings.TrimSpace(r.Header.Get("Authorization"))
	value, ok := strings.CutPrefix(header, "Bearer ")
	if !ok || expected == "" || value == "" || strings.ContainsAny(value, " \t\r\n") {
		return false
	}
	return len(value) == len(expected) && subtle.ConstantTimeCompare([]byte(value), []byte(expected)) == 1
}

func (h *Handler) create(w http.ResponseWriter, r *http.Request) {
	var request settleRequest
	if json.NewDecoder(r.Body).Decode(&request) != nil || request.TransferID == uuid.Nil || request.SourceParticipantID == uuid.Nil || request.DestinationParticipantID == uuid.Nil || request.AmountMinor <= 0 || request.IdempotencyKey == "" {
		http.Error(w, "solicitud de liquidación inválida", http.StatusBadRequest)
		return
	}
	if request.DestinationAccountID == uuid.Nil || request.ClearingAccountID == uuid.Nil || request.DestinationAccountID == request.ClearingAccountID {
		http.Error(w, "se requieren cuentas de destino y compensación válidas y distintas", http.StatusBadRequest)
		return
	}
	sourceParticipantID, ok := authenticatedQRParticipant(r)
	if !ok || sourceParticipantID != request.SourceParticipantID {
		http.Error(w, "autenticación requerida", http.StatusUnauthorized)
		return
	}
	journal, err := h.store.Settle(r.Context(), request.TransferID, request.SourceParticipantID, request.DestinationParticipantID, request.AmountMinor, request.IdempotencyKey, request.CorrelationID, request.DestinationAccountID, request.ClearingAccountID)
	if err == ErrIdempotencyConflict {
		http.Error(w, err.Error(), http.StatusConflict)
		return
	}
	if err != nil {
		http.Error(w, err.Error(), http.StatusUnprocessableEntity)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(http.StatusCreated)
	_ = json.NewEncoder(w).Encode(settleResponse{TransferID: journal.TransferID, State: "SETTLED", JournalID: journal.JournalID})
}
