CREATE TABLE adapter_request_nonce (
    request_id UUID PRIMARY KEY,
    expires_at_epoch_second BIGINT NOT NULL
);

CREATE INDEX adapter_request_nonce_expiry_idx
    ON adapter_request_nonce (expires_at_epoch_second);
