package settlement

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"database/sql"
	"encoding/base64"
	"encoding/json"
	"errors"
	"fmt"
	"github.com/google/uuid"
	"io"
	"net/http"
	"os"
	"strconv"
	"time"

	"github.com/cholopay/network/internal/adapterauth"
)

type ReceiverCreditPayload struct {
	DeliveryID           uuid.UUID `json:"deliveryId"`
	EventID              uuid.UUID `json:"eventId"`
	TransferID           uuid.UUID `json:"transferId"`
	DestinationAccountID uuid.UUID `json:"destinationAccountId"`
	ClearingAccountID    uuid.UUID `json:"clearingAccountId"`
	AmountMinor          int64     `json:"amountMinor"`
}

func (p ReceiverCreditPayload) Canonical() string {
	return fmt.Sprintf("%s:%s:%s:%s:%s:%d:USD", p.DeliveryID, p.EventID, p.TransferID, p.DestinationAccountID, p.ClearingAccountID, p.AmountMinor)
}
func SignedReceiverRequest(method, url, secret string, p ReceiverCreditPayload, now time.Time) (*http.Request, error) {
	body, err := json.Marshal(p)
	if err != nil {
		return nil, err
	}
	ts := strconv.FormatInt(now.Unix(), 10)
	requestID := uuid.NewString()
	mac := hmac.New(sha256.New, []byte(secret))
	mac.Write([]byte(ts + "." + requestID + "." + p.Canonical()))
	req, err := http.NewRequest(method, url, bytes.NewReader(body))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("X-CholoPay-Request-Timestamp", ts)
	req.Header.Set("X-CholoPay-Request-Id", requestID)
	req.Header.Set("X-CholoPay-Signature", base64.StdEncoding.EncodeToString(mac.Sum(nil)))
	return req, nil
}

const defaultReceiverHTTPTimeout = 30 * time.Second

func defaultReceiverHTTPClient() *http.Client {
	return &http.Client{Timeout: defaultReceiverHTTPTimeout}
}

type DeliveryDispatcher struct {
	Store            *Store
	Client           *http.Client
	ReceiverURL      string
	Secret           string
	LegacySecretFile string
	ReceiverTargets  map[uuid.UUID]ReceiverTarget
	Lease            time.Duration
	MaxAttempts      int
	Backoff          func(int) time.Duration
	Now              func() time.Time
}

func (d *DeliveryDispatcher) DispatchOnce(ctx context.Context) (bool, error) {
	if d.Client == nil {
		d.Client = defaultReceiverHTTPClient()
	}
	if d.Lease == 0 {
		d.Lease = time.Minute
	}
	if d.MaxAttempts == 0 {
		d.MaxAttempts = 5
	}
	if d.Backoff == nil {
		d.Backoff = func(attempt int) time.Duration {
			if attempt > 6 {
				attempt = 6
			}
			return time.Duration(1<<uint(attempt-1)) * time.Second
		}
	}
	if d.Now == nil {
		d.Now = time.Now
	}
	if err := d.Store.EnqueueEligibleDeliveries(ctx); err != nil {
		return false, err
	}
	owner := uuid.New()
	delivery, err := d.Store.ClaimDelivery(ctx, owner, d.Lease)
	if errors.Is(err, sql.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	target, err := d.receiverTarget(delivery.ReceiverParticipantID)
	if err != nil {
		return true, d.recordFailure(ctx, delivery, owner, "RECEIVER_ROUTE_NOT_FOUND", err.Error())
	}
	p := ReceiverCreditPayload{delivery.DeliveryID, delivery.EventID, delivery.TransferID, delivery.DestinationAccountID, delivery.ClearingAccountID, delivery.AmountMinor}
	keys, err := adapterauth.Load(target.SecretFile, target.Secret)
	if err != nil {
		var pathErr *os.PathError
		if target.SecretFile != "" && errors.As(err, &pathErr) {
			return true, d.recordRetry(ctx, delivery, owner, err.Error())
		}
		return true, d.recordFailure(ctx, delivery, owner, "RECEIVER_KEY_INVALID", err.Error())
	}
	req, err := SignedReceiverRequest(http.MethodPost, target.URL, string(keys.Active), p, d.Now())
	if err != nil {
		return true, d.recordFailure(ctx, delivery, owner, "CONTRACT", err.Error())
	}
	resp, err := d.Client.Do(req)
	if err != nil {
		return true, d.recordRetry(ctx, delivery, owner, err.Error())
	}
	defer resp.Body.Close()
	_, _ = io.Copy(io.Discard, resp.Body)
	if resp.StatusCode >= 200 && resp.StatusCode < 300 {
		_, err = d.Store.AcknowledgeDelivery(ctx, delivery.DeliveryID, delivery.ReceiverParticipantID, delivery.EventID)
		return true, err
	}
	if resp.StatusCode == 401 || resp.StatusCode == 403 || resp.StatusCode == 400 || resp.StatusCode == 409 {
		return true, d.recordFailure(ctx, delivery, owner, "RECEIVER_"+strconv.Itoa(resp.StatusCode), "receiver rejected delivery")
	}
	return true, d.recordRetry(ctx, delivery, owner, "ambiguous receiver transport")
}
func (d *DeliveryDispatcher) recordRetry(ctx context.Context, delivery Delivery, owner uuid.UUID, detail string) error {
	if delivery.AttemptCount >= d.MaxAttempts {
		return d.recordFailure(ctx, delivery, owner, "DELIVERY_DLQ", detail)
	}
	backoffSeconds := int64(d.Backoff(delivery.AttemptCount) / time.Second)
	if backoffSeconds < 1 {
		backoffSeconds = 1
	}
	_, err := d.Store.db.ExecContext(ctx, `UPDATE settlement_delivery SET next_attempt_at=CURRENT_TIMESTAMP+($1 * INTERVAL '1 second'),lease_owner=NULL,lease_until=NULL,updated_at=CURRENT_TIMESTAMP,failure_detail=$2 WHERE delivery_id=$3 AND lease_owner=$4`, backoffSeconds, detail, delivery.DeliveryID, owner)
	return err
}
func (d *DeliveryDispatcher) recordFailure(ctx context.Context, delivery Delivery, owner uuid.UUID, code, detail string) error {
	_, err := d.Store.db.ExecContext(ctx, `UPDATE settlement_delivery SET state='FAILED',failure_code=$1,failure_detail=$2,lease_owner=NULL,lease_until=NULL,updated_at=CURRENT_TIMESTAMP WHERE delivery_id=$3 AND lease_owner=$4`, code, detail, delivery.DeliveryID, owner)
	return err
}

func (d *DeliveryDispatcher) receiverTarget(participantID uuid.UUID) (ReceiverTarget, error) {
	if len(d.ReceiverTargets) > 0 {
		target, ok := d.ReceiverTargets[participantID]
		if !ok || target.URL == "" || (target.Secret == "" && target.SecretFile == "") {
			return ReceiverTarget{}, fmt.Errorf("no existe una ruta de entrega para el participante %s", participantID)
		}
		return target, nil
	}
	if d.ReceiverURL == "" || (d.Secret == "" && d.LegacySecretFile == "") {
		return ReceiverTarget{}, errors.New("la ruta de entrega del receptor no está configurada")
	}
	return ReceiverTarget{URL: d.ReceiverURL, Secret: d.Secret, SecretFile: d.LegacySecretFile}, nil
}

var ErrNoDelivery = errors.New("no hay entrega pendiente")
