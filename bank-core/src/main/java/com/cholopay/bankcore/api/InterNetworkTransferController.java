package com.cholopay.bankcore.api;

import com.cholopay.bankcore.security.AdapterRequestAuthenticator;
import com.cholopay.bankcore.service.InterNetworkTransferService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/internal/v1/inter-network/transfers")
public class InterNetworkTransferController {
    private final InterNetworkTransferService service;
    private final AdapterRequestAuthenticator authenticator;
    public InterNetworkTransferController(InterNetworkTransferService service, AdapterRequestAuthenticator authenticator) { this.service = service; this.authenticator = authenticator; }

    @PostMapping("/reserve")
    public ResponseEntity<InterNetworkTransferService.ReservationResult> reserve(
            @RequestHeader("X-CholoPay-Request-Timestamp") String timestamp,
            @RequestHeader("X-CholoPay-Request-Id") String requestId,
            @RequestHeader("X-CholoPay-Signature") String signature,
            @RequestHeader("Idempotency-Key") String key, @RequestBody ReservationRequest request) {
        if (request.transferId() == null || request.sourceAccountId() == null || request.sourceParticipantId() == null || request.destinationParticipantId() == null || request.sourceNetworkId() == null || request.destinationNetworkId() == null || request.correlationId() == null) {
            return ResponseEntity.badRequest().build();
        }
        // A versioned binding cannot be verified by the legacy canonical signature.
        // Reject it until the participant-scoped QR protocol is implemented.
        if (request.protocolVersion() != null || request.paymentFingerprint() != null || request.paymentFingerprintVersion() != null || request.sourceBindingVersion() != null) return ResponseEntity.status(401).build();
        if (!authenticator.verify(timestamp, requestId, canonical(request, key), signature)) return ResponseEntity.status(401).build();
        return ResponseEntity.accepted().body(service.reserve(new InterNetworkTransferService.ReservationRequest(
                request.transferId(), request.sourceAccountId(), request.sourceParticipantId(),
                request.destinationParticipantId(), request.sourceNetworkId(), request.destinationNetworkId(),
                request.amountMinor(), request.currency(), key,
                request.correlationId(), request.causationId())));
    }

    @PostMapping
    public ResponseEntity<InterNetworkTransferService.OrderResult> order(
            @RequestHeader(value = "X-CholoPay-Request-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-CholoPay-Request-Id", required = false) String requestId,
            @RequestHeader(value = "X-CholoPay-Signature", required = false) String signature,
            @RequestHeader("Idempotency-Key") String key, @RequestBody Request request) {
        if (!authenticator.verify(timestamp, requestId, canonicalOrder(request, key), signature)) return ResponseEntity.status(401).build();
        return ResponseEntity.accepted().body(service.order(new InterNetworkTransferService.OrderRequest(
                request.sourceAccountId(), request.destinationAccountId(), request.sourceParticipantId(),
                request.destinationParticipantId(), request.sourceNetworkId(), request.destinationNetworkId(),
                request.amountMinor(), request.currency(), key, request.correlationId(), request.causationId(),
                request.traceId(), request.occurredAt())));
    }

    public record ReservationRequest(UUID transferId, UUID sourceAccountId, UUID sourceParticipantId,
                                     UUID destinationParticipantId, UUID sourceNetworkId, UUID destinationNetworkId,
                                     long amountMinor, String currency,
                                     UUID correlationId, UUID causationId,
                                     @com.fasterxml.jackson.annotation.JsonAlias("protocol_version") com.fasterxml.jackson.databind.JsonNode protocolVersion,
                                     @com.fasterxml.jackson.annotation.JsonAlias("payment_fingerprint") com.fasterxml.jackson.databind.JsonNode paymentFingerprint,
                                     @com.fasterxml.jackson.annotation.JsonAlias("payment_fingerprint_version") com.fasterxml.jackson.databind.JsonNode paymentFingerprintVersion,
                                     @com.fasterxml.jackson.annotation.JsonAlias("source_binding_version") com.fasterxml.jackson.databind.JsonNode sourceBindingVersion) {}

    static String canonical(ReservationRequest request, String idempotencyKey) {
        return String.join(":", request.transferId().toString(), request.sourceAccountId().toString(),
                request.sourceParticipantId().toString(), request.destinationParticipantId().toString(),
                request.sourceNetworkId().toString(), request.destinationNetworkId().toString(), Long.toString(request.amountMinor()), request.currency(), idempotencyKey);
    }

    static String canonicalOrder(Request request, String key) {
        return java.util.stream.Stream.of(request.sourceAccountId(), request.destinationAccountId(),
                        request.sourceParticipantId(), request.destinationParticipantId(), request.sourceNetworkId(),
                        request.destinationNetworkId(), request.amountMinor(), request.currency(), key,
                        request.correlationId(), request.causationId(), request.traceId(), request.occurredAt())
                .map(value -> value == null ? "-" : java.util.Base64.getEncoder().encodeToString(
                        value.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .collect(java.util.stream.Collectors.joining(":"));
    }

    public record Request(UUID sourceAccountId, UUID destinationAccountId, UUID sourceParticipantId,
                          UUID destinationParticipantId, UUID sourceNetworkId, UUID destinationNetworkId,
                          long amountMinor, String currency, UUID correlationId, UUID causationId,
                          String traceId, java.time.Instant occurredAt) {}
}
