package com.cholopay.bankcore.api;

import com.cholopay.bankcore.service.JdbcPublicAccountService;
import com.cholopay.bankcore.service.JdbcQrReservationService;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

/** Customer-scoped local reservation API; it never verifies or consumes a QR or settles a transfer. */
@RestController
@RequestMapping("/v1/qr/reservations")
public class QrReservationController {
    private final JdbcQrReservationService reservations;
    private final String participantId;
    private final String participantUuid;
    private final String bankApiToken;
    private final boolean enabled;

    public QrReservationController(JdbcQrReservationService reservations,
                                   @Value("${cholopay.participant-id:}") String participantId,
                                   @Value("${PARTICIPANT_UUID:}") String participantUuid,
                                   @Value("${BANK_API_TOKEN:}") String bankApiToken,
                                   @Value("${cholopay.qr-reservations-enabled:false}") boolean enabled) {
        this.reservations = reservations;
        this.participantId = participantId;
        this.participantUuid = participantUuid;
        this.bankApiToken = bankApiToken;
        this.enabled = enabled;
    }

    @PostMapping
    public ResponseEntity<JdbcQrReservationService.ReservationResult> reserve(
            @RequestHeader(name = "Authorization", required = false) String authorization,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody(required = false) ReservationRequest request) {
        requireEnabled();
        UUID configuredParticipant = configuredParticipantUuid();
        String customerToken = customerToken(authorization);
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new MissingIdempotencyKeyException();
        }
        if (request == null) throw new IllegalArgumentException("reservation request is required");
        JdbcQrReservationService.ReservationResult result = reservations.reserve(participantId, configuredParticipant,
                customerToken, request.transferId(), request.sourceAccountId(), request.amountMinor(),
                request.currency(), request.protocolVersion(), request.paymentFingerprint(), idempotencyKey);
        return ResponseEntity.accepted().body(result);
    }

    @GetMapping("/{transfer_id}")
    public ResponseEntity<JdbcQrReservationService.ReservationResult> get(
            @RequestHeader(name = "Authorization", required = false) String authorization,
            @PathVariable("transfer_id") String transferId) {
        requireEnabled();
        configuredParticipantUuid();
        String customerToken = customerToken(authorization);
        UUID parsedTransferId;
        try {
            parsedTransferId = UUID.fromString(transferId);
        } catch (RuntimeException malformed) {
            throw new IllegalArgumentException("transfer_id must be a UUID");
        }
        return ResponseEntity.ok(reservations.get(participantId, customerToken, parsedTransferId));
    }

    private void requireEnabled() {
        if (!enabled) throw new ProtocolDisabledException();
        if (participantId == null || participantId.isBlank()) throw new ConfigurationMissingException();
    }

    private UUID configuredParticipantUuid() {
        try {
            return UUID.fromString(participantUuid);
        } catch (RuntimeException malformed) {
            throw new ConfigurationMissingException();
        }
    }

    private String customerToken(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) throw new SecurityException("customer bearer is required");
        String token = authorization.substring("Bearer ".length()).trim();
        if (token.isEmpty() || isBankToken(token)) throw new SecurityException("customer bearer is required");
        return token;
    }

    private boolean isBankToken(String token) {
        if (bankApiToken == null || bankApiToken.isBlank()) return false;
        return MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8), bankApiToken.getBytes(StandardCharsets.UTF_8));
    }

    @ExceptionHandler(ProtocolDisabledException.class)
    ResponseEntity<ProblemDetail> protocolDisabled() {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "qr_protocol_unavailable",
                "QR reservations are disabled until the recoverable protocol can finalize them safely");
    }

    @ExceptionHandler(ConfigurationMissingException.class)
    ResponseEntity<ProblemDetail> configurationMissing() {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "configuration_missing", "bank participant configuration is missing");
    }

    @ExceptionHandler(MissingIdempotencyKeyException.class)
    ResponseEntity<ProblemDetail> missingIdempotencyKey() {
        return problem(HttpStatus.BAD_REQUEST, "missing_idempotency_key", "Idempotency-Key is required");
    }

    @ExceptionHandler(SecurityException.class)
    ResponseEntity<ProblemDetail> unauthorized() {
        return problem(HttpStatus.UNAUTHORIZED, "unauthorized", "a customer bearer is required");
    }

    @ExceptionHandler(JdbcPublicAccountService.AccountNotAccessibleException.class)
    ResponseEntity<ProblemDetail> accountNotAccessible() {
        return problem(HttpStatus.NOT_FOUND, "account_not_found", "the customer source account was not found");
    }

    @ExceptionHandler(JdbcQrReservationService.IdempotencyConflictException.class)
    ResponseEntity<ProblemDetail> idempotencyConflict() {
        return problem(HttpStatus.CONFLICT, "idempotency_conflict", "the reservation identity conflicts with an existing operation");
    }

    @ExceptionHandler(JdbcQrReservationService.InsufficientFundsException.class)
    ResponseEntity<ProblemDetail> insufficientFunds() {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, "insufficient_funds", "available balance is insufficient");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemDetail> invalidReservation() {
        return problem(HttpStatus.BAD_REQUEST, "invalid_reservation", "the reservation request is invalid");
    }

    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<ProblemDetail> configurationOrStateUnavailable() {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "configuration_missing", "the reservation service is not configured");
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ProblemDetail> storageUnavailable() {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "storage_unavailable", "reservation storage is unavailable");
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ProblemDetail> malformedRequest() {
        return problem(HttpStatus.BAD_REQUEST, "invalid_reservation", "the reservation request body is malformed");
    }

    private ResponseEntity<ProblemDetail> problem(HttpStatus status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setTitle(code);
        problem.setProperty("code", code);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problem);
    }

    public record ReservationRequest(
            @JsonProperty("protocol_version") String protocolVersion,
            @JsonProperty("transfer_id") UUID transferId,
            @JsonProperty("source_account_id") UUID sourceAccountId,
            @JsonProperty("amount_minor") long amountMinor,
            String currency,
            @JsonProperty("payment_fingerprint") String paymentFingerprint) { }

    private static final class ProtocolDisabledException extends RuntimeException { }
    private static final class ConfigurationMissingException extends RuntimeException { }
    private static final class MissingIdempotencyKeyException extends RuntimeException { }
}
