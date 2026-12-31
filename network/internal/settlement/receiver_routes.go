package settlement

import (
	"errors"
	"fmt"
	"path/filepath"
	"strings"

	"github.com/google/uuid"
)

// ReceiverTarget identifica el endpoint y la credencial sintética de un banco receptor.
type ReceiverTarget struct {
	URL        string
	Secret     string
	SecretFile string
}

// ParseReceiverRoutes interpreta: participant-uuid=url|secret,participant-uuid=url|secret.
func ParseReceiverRoutes(value string) (map[uuid.UUID]ReceiverTarget, error) {
	routes := make(map[uuid.UUID]ReceiverTarget)
	if strings.TrimSpace(value) == "" {
		return routes, nil
	}
	for _, rawRoute := range strings.Split(value, ",") {
		parts := strings.SplitN(strings.TrimSpace(rawRoute), "=", 2)
		if len(parts) != 2 {
			return nil, errors.New("BANK_RECEIVER_ROUTES contiene una ruta sin separador")
		}
		participantID, err := uuid.Parse(strings.TrimSpace(parts[0]))
		if err != nil || participantID == uuid.Nil {
			return nil, fmt.Errorf("BANK_RECEIVER_ROUTES contiene un participante inválido: %q", parts[0])
		}
		endpoint := strings.SplitN(parts[1], "|", 2)
		if len(endpoint) != 2 || strings.TrimSpace(endpoint[0]) == "" || strings.TrimSpace(endpoint[1]) == "" {
			return nil, errors.New("BANK_RECEIVER_ROUTES requiere URL y secreto para cada participante")
		}
		if _, exists := routes[participantID]; exists {
			return nil, fmt.Errorf("BANK_RECEIVER_ROUTES duplica el participante %s", participantID)
		}
		routes[participantID] = ReceiverTarget{URL: strings.TrimSpace(endpoint[0]), Secret: strings.TrimSpace(endpoint[1])}
	}
	return routes, nil
}

// ApplyReceiverKeyFiles assigns authoritative per-participant key files.
// The legacy route parser is intentionally unchanged.
func ApplyReceiverKeyFiles(routes map[uuid.UUID]ReceiverTarget, value string) (map[uuid.UUID]ReceiverTarget, error) {
	if strings.TrimSpace(value) == "" {
		return routes, nil
	}
	seen := make(map[uuid.UUID]bool)
	for _, raw := range strings.Split(value, ",") {
		parts := strings.SplitN(strings.TrimSpace(raw), "=", 2)
		if len(parts) != 2 {
			return nil, errors.New("BANK_RECEIVER_KEY_FILES contiene una ruta sin separador")
		}
		id, err := uuid.Parse(strings.TrimSpace(parts[0]))
		path := strings.TrimSpace(parts[1])
		if err != nil || id == uuid.Nil || path == "" || !filepath.IsAbs(path) {
			return nil, errors.New("BANK_RECEIVER_KEY_FILES requiere participante válido y ruta absoluta")
		}
		if seen[id] {
			return nil, fmt.Errorf("BANK_RECEIVER_KEY_FILES duplica el participante %s", id)
		}
		seen[id] = true
		target, ok := routes[id]
		if !ok {
			return nil, fmt.Errorf("BANK_RECEIVER_KEY_FILES referencia participante desconocido %s", id)
		}
		target.SecretFile = path
		routes[id] = target
	}
	return routes, nil
}
