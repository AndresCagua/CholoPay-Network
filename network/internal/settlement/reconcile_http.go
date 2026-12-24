package settlement

import (
	"encoding/json"
	"fmt"
	"github.com/google/uuid"
	"net/http"
	"strconv"
	"time"
)

const reconciliationExportFilename = "reconciliation-runs.csv"

type ReconciliationHandler struct{ store *Store }

func NewReconciliationHandler(store *Store) *ReconciliationHandler {
	return &ReconciliationHandler{store: store}
}
func (h *ReconciliationHandler) Register(mux *http.ServeMux) {
	mux.HandleFunc("POST /internal/v1/reconciliation/runs", h.create)
	mux.HandleFunc("GET /internal/v1/reconciliation/runs/{id}", h.get)
	mux.HandleFunc("GET /internal/v1/reconciliation/runs/{id}/differences", h.differences)
	mux.HandleFunc("GET /internal/v1/reconciliation/runs", h.list)
	mux.HandleFunc("GET /internal/v1/reconciliation/export", h.export)
}
func (h *ReconciliationHandler) create(w http.ResponseWriter, r *http.Request) {
	if !authorizedReplayBearer(r) {
		http.Error(w, "autenticación requerida", http.StatusUnauthorized)
		return
	}
	var targetTransferID *uuid.UUID
	if raw := r.URL.Query().Get("transfer_id"); raw != "" {
		parsed, err := uuid.Parse(raw)
		if err != nil {
			http.Error(w, "transfer_id inválido", http.StatusBadRequest)
			return
		}
		targetTransferID = &parsed
	}
	result, err := h.store.ReconcileForTransfer(r.Context(), uuid.New(), targetTransferID)
	if err != nil {
		http.Error(w, "falló la conciliación", http.StatusInternalServerError)
		return
	}
	writeJSON(w, http.StatusCreated, result)
}
func (h *ReconciliationHandler) list(w http.ResponseWriter, r *http.Request) {
	if !authorizedReplayBearer(r) {
		writeReconciliationError(w, http.StatusUnauthorized, "autenticación requerida")
		return
	}
	offset, limit := reconciliationPage(r)
	items, err := h.store.ListReconciliationRuns(r.Context(), offset, limit+1)
	if err != nil {
		writeReconciliationError(w, http.StatusServiceUnavailable, "reconciliación no disponible")
		return
	}
	hasMore := len(items) > limit
	if hasMore {
		items = items[:limit]
	}
	writeJSON(w, http.StatusOK, map[string]any{"items": items, "offset": offset, "limit": limit, "has_more": hasMore})
}
func (h *ReconciliationHandler) export(w http.ResponseWriter, r *http.Request) {
	if !authorizedReplayBearer(r) {
		writeReconciliationError(w, http.StatusUnauthorized, "autenticación requerida")
		return
	}
	offset, limit := reconciliationPage(r)
	items, err := h.store.ListReconciliationRuns(r.Context(), offset, limit+1)
	if err != nil {
		writeReconciliationError(w, http.StatusServiceUnavailable, "reconciliación no disponible")
		return
	}
	hasMore := len(items) > limit
	if hasMore {
		items = items[:limit]
	}
	w.Header().Set("Content-Type", "text/csv; charset=utf-8")
	w.Header().Set("Content-Disposition", "attachment; filename="+reconciliationExportFilename)
	w.Header().Set("X-Has-More", strconv.FormatBool(hasMore))
	w.Header().Set("X-Next-Offset", strconv.Itoa(offset+len(items)))
	w.Write([]byte("run_id,started_at,completed_at,difference_count\n"))
	for _, item := range items {
		completed := ""
		if item.CompletedAt != nil {
			completed = item.CompletedAt.UTC().Format(time.RFC3339Nano)
		}
		fmt.Fprintf(w, "%s,%s,%s,%d\n", item.RunID, item.StartedAt.UTC().Format(time.RFC3339Nano), completed, item.DifferenceCount)
	}
}
func (h *ReconciliationHandler) differences(w http.ResponseWriter, r *http.Request) {
	if !authorizedReplayBearer(r) {
		writeReconciliationError(w, http.StatusUnauthorized, "autenticación requerida")
		return
	}
	id, err := uuid.Parse(r.PathValue("id"))
	if err != nil {
		writeReconciliationError(w, http.StatusBadRequest, "identificador inválido")
		return
	}
	offset, limit := reconciliationPage(r)
	items, err := h.store.ReconciliationDifferences(r.Context(), id, offset, limit+1)
	if err != nil {
		writeReconciliationError(w, http.StatusServiceUnavailable, "reconciliación no disponible")
		return
	}
	hasMore := len(items) > limit
	if hasMore {
		items = items[:limit]
	}
	writeJSON(w, http.StatusOK, map[string]any{"items": items, "offset": offset, "limit": limit, "has_more": hasMore})
}
func reconciliationPageValue(offset, limit int) [2]int {
	if offset < 0 {
		offset = 0
	}
	if limit <= 0 || limit > 100 {
		limit = 100
	}
	return [2]int{offset, limit}
}
func reconciliationPage(r *http.Request) (int, int) {
	offset, _ := strconv.Atoi(r.URL.Query().Get("offset"))
	limit, _ := strconv.Atoi(r.URL.Query().Get("limit"))
	page := reconciliationPageValue(offset, limit)
	return page[0], page[1]
}
func writeReconciliationError(w http.ResponseWriter, status int, message string) {
	writeJSON(w, status, map[string]string{"error": http.StatusText(status), "message": message})
}

func (h *ReconciliationHandler) get(w http.ResponseWriter, r *http.Request) {
	if !authorizedReplayBearer(r) {
		http.Error(w, "autenticación requerida", http.StatusUnauthorized)
		return
	}
	id, err := uuid.Parse(r.PathValue("id"))
	if err != nil {
		http.Error(w, "identificador de ejecución inválido", http.StatusBadRequest)
		return
	}
	result, err := h.store.ReconciliationRun(r.Context(), id)
	if err != nil {
		http.Error(w, "ejecución de conciliación no encontrada", http.StatusNotFound)
		return
	}
	writeJSON(w, http.StatusOK, result)
}
func writeJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}
