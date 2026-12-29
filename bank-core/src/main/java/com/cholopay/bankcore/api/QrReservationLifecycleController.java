package com.cholopay.bankcore.api;

import com.cholopay.bankcore.security.AdapterRequestAuthenticator;
import com.cholopay.bankcore.service.JdbcQrReservationService;
import com.cholopay.bankcore.service.QrReservationLifecycleService;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/** Bank-to-bank lifecycle boundary. Every terminal decision is authenticated and explicit. */
@RestController
@RequestMapping("/v1/qr/reservations")
public class QrReservationLifecycleController {
    private final QrReservationLifecycleService lifecycle;
    private final AdapterRequestAuthenticator authenticator;
    private final String participantId;
    private final String participantUuid;
    public QrReservationLifecycleController(QrReservationLifecycleService lifecycle,
                                             AdapterRequestAuthenticator authenticator,
                                             @Value("${cholopay.participant-id:}") String participantId,
                                             @Value("${PARTICIPANT_UUID:}") String participantUuid) {
        this.lifecycle = lifecycle;
        this.authenticator = authenticator;
        this.participantId = participantId;
        this.participantUuid = participantUuid;
    }

    @PostMapping("/{transfer_id}/capture")
    public ResponseEntity<JdbcQrReservationService.LifecycleResult> capture(
            @PathVariable UUID transfer_id, @RequestHeader("X-Adapter-Timestamp") String timestamp,
            @RequestHeader("X-Adapter-Request-Id") String requestId, @RequestHeader("X-Adapter-Signature") String signature,
            @RequestHeader("Idempotency-Key") String idempotencyKey, @RequestBody LifecycleRequest request) {
        authenticate(timestamp, requestId, signature, canonical("CAPTURE", transfer_id, idempotencyKey, request), request.sourceParticipantId());
        return ResponseEntity.ok(lifecycle.capture(participantId, request.sourceParticipantId(), transfer_id,
                request.sourceAccountId(), request.amountMinor(), request.currency(), request.protocolVersion(),
                request.paymentFingerprint(), idempotencyKey, request.centralStatus(), request.evidenceReference(),
                request.centralJournalId(), request.evidenceHash()));
    }

    @PostMapping("/{transfer_id}/release")
    public ResponseEntity<JdbcQrReservationService.LifecycleResult> release(
            @PathVariable UUID transfer_id, @RequestHeader("X-Adapter-Timestamp") String timestamp,
            @RequestHeader("X-Adapter-Request-Id") String requestId, @RequestHeader("X-Adapter-Signature") String signature,
            @RequestHeader("Idempotency-Key") String idempotencyKey, @RequestBody LifecycleRequest request) {
        authenticate(timestamp, requestId, signature, canonical("RELEASE", transfer_id, idempotencyKey, request), request.sourceParticipantId());
        return ResponseEntity.ok(lifecycle.release(participantId, request.sourceParticipantId(), transfer_id,
                request.sourceAccountId(), request.amountMinor(), request.currency(), request.protocolVersion(),
                request.paymentFingerprint(), idempotencyKey, request.centralStatus(), request.evidenceReference(),
                request.centralJournalId(), request.evidenceHash()));
    }

    private void authenticate(String timestamp, String requestId, String signature, String payload, UUID sourceParticipantId) {
        UUID configured;
        try { configured = UUID.fromString(participantUuid); }
        catch (RuntimeException e) { throw new SecurityException("invalid bank participant configuration"); }
        if (sourceParticipantId == null || !configured.equals(sourceParticipantId)
                || !authenticator.verify(timestamp, requestId, payload, signature))
            throw new SecurityException("invalid adapter authentication");
    }

    @ExceptionHandler(SecurityException.class)
    ResponseEntity<Void> unauthorized() { return ResponseEntity.status(401).build(); }

    @ExceptionHandler(JdbcQrReservationService.IdempotencyConflictException.class)
    ResponseEntity<Void> conflict() { return ResponseEntity.status(409).build(); }

    @ExceptionHandler(JdbcQrReservationService.LifecycleConflictException.class)
    ResponseEntity<Void> lifecycleConflict() { return ResponseEntity.status(409).build(); }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<Void> unavailable() { return ResponseEntity.status(503).build(); }

    public static String canonical(String operation, UUID transferId, String idempotencyKey, LifecycleRequest r) {
        return frame(operation) + frame(transferId == null ? null : transferId.toString()) + frame(idempotencyKey)
                + frame(r.sourceParticipantId() == null ? null : r.sourceParticipantId().toString())
                + frame(r.sourceAccountId() == null ? null : r.sourceAccountId().toString())
                + frame(Long.toString(r.amountMinor())) + frame(r.currency()) + frame(r.protocolVersion())
                + frame(r.paymentFingerprint()) + frame(r.centralStatus())
                + frame(r.evidenceReference() == null ? null : r.evidenceReference().toString())
                + frame(r.centralJournalId() == null ? null : r.centralJournalId().toString()) + frame(r.evidenceHash());
    }

    private static String frame(String value) { return value == null ? "-1:" : value.length() + ":" + value; }

    public record LifecycleRequest(@JsonProperty("source_participant_id") UUID sourceParticipantId,
            @JsonProperty("source_account_id") UUID sourceAccountId, @JsonProperty("amount_minor") long amountMinor,
            String currency, @JsonProperty("protocol_version") String protocolVersion,
            @JsonProperty("payment_fingerprint") String paymentFingerprint,
            @JsonProperty("central_status") String centralStatus,
            @JsonProperty("evidence_reference") UUID evidenceReference,
            @JsonProperty("central_journal_id") UUID centralJournalId,
            @JsonProperty("evidence_hash") String evidenceHash) { }
}
