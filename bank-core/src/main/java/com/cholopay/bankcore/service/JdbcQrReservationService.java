package com.cholopay.bankcore.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** Bank-local customer-scoped reservations; this service does not create settlement instructions. */
@Service
public class JdbcQrReservationService {
    public static final String PROTOCOL_VERSION = "p22-qr-v1";

    private final JdbcTemplate jdbc;

    public JdbcQrReservationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public ReservationResult reserve(String participantId, UUID sourceParticipantId, String customerToken,
                                     UUID transferId, UUID sourceAccountId, long amountMinor, String currency,
                                     String protocolVersion, String paymentFingerprint, String idempotencyKey) {
        validateRequest(participantId, sourceParticipantId, customerToken, transferId, sourceAccountId,
                amountMinor, currency, protocolVersion, paymentFingerprint, idempotencyKey);

        String tokenHash = JdbcPublicAccountService.hashToken(customerToken);
        CustomerAccount account = ownedAccount(participantId, tokenHash, sourceAccountId);
        if (!"USD".equalsIgnoreCase(currency) || !account.currency().equalsIgnoreCase(currency)) {
            throw new IllegalArgumentException("currency must match the customer source account");
        }
        String requestHash = requestHash(sourceParticipantId, transferId, sourceAccountId, amountMinor,
                currency.toUpperCase(Locale.ROOT), protocolVersion, paymentFingerprint);

        lockTransfer(transferId);
        StoredReservation existing = storedReservation(transferId);
        if (existing != null) {
            if (!existing.customerId().equals(account.customerId())) {
                throw new JdbcPublicAccountService.AccountNotAccessibleException();
            }
            if (!existing.sourceParticipantId().equals(sourceParticipantId)
                    || !existing.idempotencyKey().equals(idempotencyKey)
                    || !existing.requestHash().equals(requestHash)) {
                throw new IdempotencyConflictException();
            }
            return existing.result(true);
        }

        List<UUID> legacyReservation = jdbc.query(
                "SELECT account_id FROM balance_reservation WHERE transfer_id = ?",
                (rs, row) -> rs.getObject(1, UUID.class), transferId);
        if (!legacyReservation.isEmpty()) {
            if (!legacyReservation.get(0).equals(sourceAccountId)) {
                throw new JdbcPublicAccountService.AccountNotAccessibleException();
            }
            throw new IdempotencyConflictException();
        }

        Integer keyUse = jdbc.queryForObject(
                "SELECT COUNT(*) FROM qr_reservation_operation WHERE customer_id = ? AND source_participant_id = ? AND operation_type = 'RESERVE' AND idempotency_key = ?",
                Integer.class, account.customerId(), sourceParticipantId, idempotencyKey);
        if (keyUse != null && keyUse > 0) throw new IdempotencyConflictException();
        if (account.postedBalanceMinor() - account.reservedBalanceMinor() < amountMinor) {
            throw new InsufficientFundsException();
        }

        UUID reservationId = UUID.randomUUID();
        try {
            jdbc.update("INSERT INTO balance_reservation "
                            + "(id, account_id, transfer_id, amount_minor, status, request_hash, currency, protocol_version, source_participant_id, payment_fingerprint) "
                            + "VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?, ?, ?, ?)",
                    reservationId, sourceAccountId, transferId, amountMinor, requestHash,
                    currency.toUpperCase(Locale.ROOT), protocolVersion, sourceParticipantId, paymentFingerprint);
            int updated = jdbc.update("UPDATE ledger_account SET reserved_balance_minor = reserved_balance_minor + ? "
                            + "WHERE id = ? AND posted_balance_minor - reserved_balance_minor >= ?",
                    amountMinor, sourceAccountId, amountMinor);
            if (updated != 1) throw new InsufficientFundsException();
            jdbc.update("INSERT INTO qr_reservation_operation "
                            + "(id, transfer_id, reservation_id, customer_id, source_participant_id, operation_type, idempotency_key, request_hash, result_status) "
                            + "VALUES (?, ?, ?, ?, ?, 'RESERVE', ?, ?, 'ACTIVE')",
                    UUID.randomUUID(), transferId, reservationId, account.customerId(), sourceParticipantId,
                    idempotencyKey, requestHash);
        } catch (DuplicateKeyException duplicate) {
            throw new IdempotencyConflictException();
        }
        return new ReservationResult(transferId, reservationId, sourceAccountId, amountMinor,
                currency.toUpperCase(Locale.ROOT), "ACTIVE", false);
    }

    @Transactional(readOnly = true)
    public ReservationResult get(String participantId, String customerToken, UUID transferId) {
        if (participantId == null || participantId.isBlank()) throw new IllegalStateException("participant configuration is missing");
        if (customerToken == null || customerToken.isBlank()) throw new SecurityException("customer bearer is required");
        if (transferId == null) throw new IllegalArgumentException("transfer_id is required");
        String tokenHash = JdbcPublicAccountService.hashToken(customerToken);
        List<ReservationResult> rows = jdbc.query(
                "SELECT r.transfer_id, r.id, r.account_id, r.amount_minor, r.currency, r.status "
                        + "FROM balance_reservation r JOIN qr_reservation_operation o ON o.reservation_id = r.id "
                        + "JOIN public_customer c ON c.id = o.customer_id "
                        + "WHERE r.transfer_id = ? AND o.operation_type = 'RESERVE' "
                        + "AND c.participant_id = ? AND c.api_token_hash = ?",
                (rs, row) -> new ReservationResult(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getLong(4), rs.getString(5), rs.getString(6), false),
                transferId, participantId, tokenHash);
        if (rows.isEmpty()) throw new JdbcPublicAccountService.AccountNotAccessibleException();
        return rows.get(0);
    }

    private CustomerAccount ownedAccount(String participantId, String tokenHash, UUID sourceAccountId) {
        List<CustomerAccount> rows = jdbc.query(
                "SELECT c.id, a.currency, a.posted_balance_minor, a.reserved_balance_minor "
                        + "FROM ledger_account a JOIN public_customer c ON c.id = a.customer_id "
                        + "WHERE a.id = ? AND c.participant_id = ? AND c.api_token_hash = ? FOR UPDATE OF a",
                (rs, row) -> new CustomerAccount(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getLong(3), rs.getLong(4)), sourceAccountId, participantId, tokenHash);
        if (rows.isEmpty()) throw new JdbcPublicAccountService.AccountNotAccessibleException();
        return rows.get(0);
    }

    private StoredReservation storedReservation(UUID transferId) {
        List<StoredReservation> rows = jdbc.query(
                "SELECT r.id, r.account_id, r.transfer_id, r.amount_minor, r.currency, r.status, "
                        + "o.customer_id, o.source_participant_id, o.idempotency_key, o.request_hash "
                        + "FROM balance_reservation r JOIN qr_reservation_operation o ON o.reservation_id = r.id "
                        + "WHERE r.transfer_id = ? AND o.operation_type = 'RESERVE'",
                (rs, row) -> new StoredReservation(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getLong(4), rs.getString(5), rs.getString(6),
                        rs.getObject(7, UUID.class), rs.getObject(8, UUID.class), rs.getString(9), rs.getString(10)),
                transferId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private void lockTransfer(UUID transferId) {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            try (var statement = connection.prepareStatement("SELECT pg_advisory_xact_lock(hashtext(?))")) {
                statement.setString(1, "p22-qr-reservation:" + transferId);
                try (var result = statement.executeQuery()) {
                    if (!result.next()) throw new IllegalStateException("reservation lock was not acquired");
                }
            }
            return null;
        });
    }

    private void validateRequest(String participantId, UUID sourceParticipantId, String customerToken,
                                 UUID transferId, UUID sourceAccountId, long amountMinor, String currency,
                                 String protocolVersion, String paymentFingerprint, String idempotencyKey) {
        if (participantId == null || participantId.isBlank() || sourceParticipantId == null) {
            throw new IllegalStateException("participant configuration is missing");
        }
        if (customerToken == null || customerToken.isBlank()) throw new SecurityException("customer bearer is required");
        if (transferId == null || transferId.equals(new UUID(0, 0)) || sourceAccountId == null || sourceAccountId.equals(new UUID(0, 0))) {
            throw new IllegalArgumentException("transfer_id and source_account_id are required");
        }
        if (amountMinor <= 0) throw new IllegalArgumentException("amount_minor must be positive");
        if (!"USD".equalsIgnoreCase(currency)) throw new IllegalArgumentException("currency must be USD");
        if (!PROTOCOL_VERSION.equals(protocolVersion)) throw new IllegalArgumentException("protocol_version is unsupported");
        if (paymentFingerprint == null || !paymentFingerprint.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("payment_fingerprint must be a lowercase SHA-256 digest");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 160) {
            throw new IllegalArgumentException("Idempotency-Key is required and limited to 160 characters");
        }
    }

    private String requestHash(UUID sourceParticipantId, UUID transferId, UUID sourceAccountId, long amountMinor,
                               String currency, String protocolVersion, String paymentFingerprint) {
        String canonical = String.join("\n", sourceParticipantId.toString(), transferId.toString(),
                sourceAccountId.toString(), Long.toString(amountMinor), currency, protocolVersion, paymentFingerprint);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("could not hash reservation identity", e);
        }
    }

    private record CustomerAccount(UUID customerId, String currency, long postedBalanceMinor, long reservedBalanceMinor) { }
    private record StoredReservation(UUID reservationId, UUID sourceAccountId, UUID transferId, long amountMinor,
                                     String currency, String status, UUID customerId, UUID sourceParticipantId,
                                     String idempotencyKey, String requestHash) {
        ReservationResult result(boolean replayed) {
            return new ReservationResult(transferId, reservationId, sourceAccountId, amountMinor, currency, status, replayed);
        }
    }

    public record ReservationResult(
            @JsonProperty("transfer_id") UUID transferId,
            @JsonProperty("reservation_id") UUID reservationId,
            @JsonProperty("source_account_id") UUID sourceAccountId,
            @JsonProperty("amount_minor") long amountMinor,
            String currency,
            String status,
            boolean replayed) { }

    public static final class IdempotencyConflictException extends RuntimeException { }
    public static final class InsufficientFundsException extends RuntimeException { }
}
