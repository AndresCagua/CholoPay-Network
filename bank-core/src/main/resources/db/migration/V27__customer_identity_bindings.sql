-- Identity links are administered by the owning bank; tokens are never stored here.
CREATE TABLE customer_identity_binding (
    id UUID PRIMARY KEY,
    participant_id VARCHAR(120) NOT NULL,
    issuer VARCHAR(512) NOT NULL,
    subject VARCHAR(255) NOT NULL,
    customer_id UUID NOT NULL REFERENCES public_customer(id),
    active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (participant_id, issuer, subject)
);
