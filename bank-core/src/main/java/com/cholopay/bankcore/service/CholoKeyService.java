package com.cholopay.bankcore.service;

import java.time.Instant;
import java.util.UUID;

public interface CholoKeyService {
    Key create(String participant, UUID participantUuid, UUID network, String customerToken, UUID accountId, String type, String value, String kind, String idempotency);
    Key get(String participant, UUID participantUuid, String customerToken, UUID keyId);
    void transition(String participant, UUID participantUuid, String customerToken, UUID keyId, String action, String idempotency);
    String staticQr(String participant, UUID participantUuid, String customerToken, UUID keyId);
    String dynamicQr(String participant, UUID participantUuid, String customerToken, UUID keyId, long amountMinor, String reference, Instant expiresAt);
    Verification verifyQr(String payload);
    default Preview previewQr(String participant, UUID participantId, UUID customerId, String payload) { throw new UnsupportedOperationException(); }
    default Preview ownerPreview(String participant, UUID participantId, String payload) { throw new UnsupportedOperationException(); }
    record Preview(UUID ownerParticipantId, String ownerParticipantCode, UUID qrKeyId, String payloadHash, String recipientKey, String kind, Long amountMinor, String currency, String reference) {}
    final class PreviewRejectedException extends RuntimeException { public PreviewRejectedException() { super(); } }
    OwnerClaim claimOwnerQr(String ownerToken, UUID transferId, UUID destinationParticipantId, UUID destinationAccountId, UUID requestedKeyId, long amountMinor,
                             String currency, String kind, String payloadHash, UUID payloadId, Instant expiresAt,
                             String reference, String idempotencyKey);
    PaymentResult payQr(String participant, UUID participantUuid, UUID sourceNetwork, String customerToken,
                        UUID sourceAccountId, String payload, Long amountMinor, String idempotencyKey);
    PaymentResult payQrForCustomer(String participant, UUID participantUuid, UUID sourceNetwork, UUID customerId,
                                   UUID sourceAccountId, String payload, Long amountMinor, String idempotencyKey);
    record Key(UUID keyId, String keyType, String keyValue, UUID accountId, String accountKind, String status, long version) {}
    record Verification(boolean accepted, String reason, UUID keyId, long amountMinor, String reference, Instant expiresAt) {}
    record OwnerClaim(UUID transferId, String idempotencyKey, UUID destinationParticipantId, UUID destinationAccountId, UUID keyId, String kind, String payloadHash, UUID payloadId, Instant expiresAt, long amountMinor, String currency, String reference, boolean replayed, String status, UUID decisionId, String authorizationReference) {
        public OwnerClaim(UUID transferId, String idempotencyKey, UUID destinationParticipantId, UUID destinationAccountId, UUID keyId, String kind, String payloadHash, UUID payloadId, Instant expiresAt, long amountMinor, String currency, String reference, boolean replayed) {
            this(transferId, idempotencyKey, destinationParticipantId, destinationAccountId, keyId, kind, payloadHash, payloadId, expiresAt, amountMinor, currency, reference, replayed, "CLAIMED", null, null);
        }
    }
    record PaymentResult(UUID transferId, UUID journalId, UUID eventId, String state, long amountMinor, String currency, String reference) {}
    final class PaymentException extends RuntimeException {
        private final int status;
        private final String code;
        public PaymentException(int status, String code, String detail) { super(detail); this.status = status; this.code = code; }
        public int status() { return status; }
        public String code() { return code; }
    }
}
