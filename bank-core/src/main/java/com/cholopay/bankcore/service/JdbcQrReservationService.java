package com.cholopay.bankcore.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Value;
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
    private final String interbankClearingAccount;

    public JdbcQrReservationService(JdbcTemplate jdbc,
                                    @Value("${cholopay.qr-reservations.interbank-clearing-account-id:}") String interbankClearingAccount) {
        this.jdbc = jdbc;
        this.interbankClearingAccount = interbankClearingAccount;
    }

    /** Fails closed unless the configured payer clearing account is a bank-owned USD ledger account. */
    public UUID requireInterbankClearingAccount(String participantId, UUID sourceAccountId) {
        if (interbankClearingAccount == null || interbankClearingAccount.isBlank())
            throw new IllegalStateException("payer-bank interbank clearing account is not configured");
        final UUID clearingId;
        try { clearingId = UUID.fromString(interbankClearingAccount); }
        catch (IllegalArgumentException invalid) { throw new IllegalStateException("payer-bank interbank clearing account is invalid"); }
        if (clearingId.equals(sourceAccountId))
            throw new IllegalStateException("source and interbank clearing accounts must differ");
        Integer valid = jdbc.queryForObject("SELECT COUNT(*) FROM ledger_account WHERE id=? AND participant_id=? AND currency='USD' AND customer_id IS NULL",
                Integer.class, clearingId, participantId);
        if (valid == null || valid != 1)
            throw new IllegalStateException("configured payer-bank clearing account is unavailable");
        return clearingId;
    }

    /** Applies a bank-owned capture only when the central network has durably authenticated SETTLED evidence. */
    @Transactional
    public LifecycleResult capture(String participantId, UUID sourceParticipantId, UUID transferId,
                                   UUID sourceAccountId, long amountMinor, String currency,
                                   String protocolVersion, String paymentFingerprint, String idempotencyKey,
                                   String centralStatus, UUID evidenceReference, UUID centralJournalId,
                                   String evidenceHash) {
        return finish(participantId, sourceParticipantId, transferId, sourceAccountId, amountMinor, currency,
                protocolVersion, paymentFingerprint, idempotencyKey, "CAPTURE", centralStatus,
                evidenceReference, centralJournalId, evidenceHash, false);
    }

    /** Releases only an active reservation on authenticated terminal rejection evidence. */
    @Transactional
    public LifecycleResult release(String participantId, UUID sourceParticipantId, UUID transferId,
                                   UUID sourceAccountId, long amountMinor, String currency,
                                   String protocolVersion, String paymentFingerprint, String idempotencyKey,
                                   String centralStatus, UUID evidenceReference, UUID centralJournalId,
                                   String evidenceHash) {
        return finish(participantId, sourceParticipantId, transferId, sourceAccountId, amountMinor, currency,
                protocolVersion, paymentFingerprint, idempotencyKey, "RELEASE", centralStatus,
                evidenceReference, centralJournalId, evidenceHash, false);
    }

    /** Worker-only terminal recovery. A different key is accepted only for an already-persisted operation
     * whose complete economic and evidence request hash is identical. */
    @Transactional
    public LifecycleResult captureWorkerRecovery(String participantId, UUID sourceParticipantId, UUID transferId,
                                   UUID sourceAccountId, long amountMinor, String currency,
                                   String protocolVersion, String paymentFingerprint, String idempotencyKey,
                                   String centralStatus, UUID evidenceReference, UUID centralJournalId,
                                   String evidenceHash) {
        return finish(participantId, sourceParticipantId, transferId, sourceAccountId, amountMinor, currency,
                protocolVersion, paymentFingerprint, idempotencyKey, "CAPTURE", centralStatus,
                evidenceReference, centralJournalId, evidenceHash, true);
    }

    @Transactional
    public LifecycleResult releaseWorkerRecovery(String participantId, UUID sourceParticipantId, UUID transferId,
                                   UUID sourceAccountId, long amountMinor, String currency,
                                   String protocolVersion, String paymentFingerprint, String idempotencyKey,
                                   String centralStatus, UUID evidenceReference, UUID centralJournalId,
                                   String evidenceHash) {
        return finish(participantId, sourceParticipantId, transferId, sourceAccountId, amountMinor, currency,
                protocolVersion, paymentFingerprint, idempotencyKey, "RELEASE", centralStatus,
                evidenceReference, centralJournalId, evidenceHash, true);
    }

    private LifecycleResult finish(String participantId, UUID sourceParticipantId, UUID transferId,
                                   UUID sourceAccountId, long amountMinor, String currency,
                                   String protocolVersion, String paymentFingerprint, String idempotencyKey,
                                   String operation, String centralStatus, UUID evidenceReference,
                                   UUID centralJournalId, String evidenceHash, boolean workerRecovery) {
        validateRequest(participantId, sourceParticipantId, transferId, sourceAccountId, amountMinor,
                currency, protocolVersion, paymentFingerprint, idempotencyKey);
        if (evidenceReference == null || evidenceHash == null || !evidenceHash.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("durable central evidence is required");
        if ("CAPTURE".equals(operation) && (!"SETTLED_JOURNAL_COMMITTED".equals(centralStatus)
                || centralJournalId == null || !evidenceReference.equals(centralJournalId)))
            throw new IllegalArgumentException("capture requires exact central SETTLED journal evidence");
        if ("RELEASE".equals(operation) && (!"REJECTED_TERMINAL_EVIDENCE".equals(centralStatus)
                || centralJournalId != null))
            throw new IllegalArgumentException("release requires exact central terminal rejection evidence");
        lockTransfer(transferId);
        StoredLifecycle existing = lifecycle(transferId, operation);
        UUID clearingId = existing == null && "CAPTURE".equals(operation)
                ? requireInterbankClearingAccount(participantId, sourceAccountId)
                : existing == null ? null : existing.clearingAccountId();
        String requestHash = lifecycleHash(sourceParticipantId, transferId, sourceAccountId, amountMinor,
                currency.toUpperCase(Locale.ROOT), protocolVersion, paymentFingerprint, operation,
                centralStatus, evidenceReference, centralJournalId, evidenceHash, clearingId);
        if (existing != null) {
            if (!existing.requestHash().equals(requestHash)
                    || (!workerRecovery && !existing.idempotencyKey().equals(idempotencyKey)))
                throw new IdempotencyConflictException();
            return new LifecycleResult(transferId, existing.reservationId(), operation, existing.operationId(), existing.journalId(), true);
        }
        StoredReservation reservation = storedReservation(transferId);
        if (reservation == null || !reservation.sourceAccountId().equals(sourceAccountId)
                || !reservation.sourceParticipantId().equals(sourceParticipantId)
                || reservation.amountMinor() != amountMinor || !reservation.currency().equalsIgnoreCase(currency)
                || !protocolVersion.equals(reservation.protocolVersion())
                || !paymentFingerprint.equals(reservation.paymentFingerprint())
                || !reservation.status().equals("ACTIVE")) throw new LifecycleConflictException();
        if (clearingId != null && clearingId.equals(sourceAccountId))
            throw new IllegalStateException("source and interbank clearing accounts must differ");
        List<UUID> accounts = clearingId == null ? List.of(sourceAccountId)
                : List.of(sourceAccountId, clearingId).stream().sorted().toList();
        List<UUID> lockedAccounts = jdbc.query("SELECT id FROM ledger_account WHERE id IN (" + "?,".repeat(accounts.size()).replaceAll(",$", "") + ") ORDER BY id FOR UPDATE",
                (rs, row) -> rs.getObject(1, UUID.class), accounts.toArray());
        if (lockedAccounts.size() != accounts.size())
            throw new IllegalStateException("configured interbank clearing account is unavailable");
        if (clearingId != null) {
            Integer validClearing = jdbc.queryForObject("SELECT COUNT(*) FROM ledger_account WHERE id=? AND participant_id=? AND currency='USD' AND customer_id IS NULL",
                    Integer.class, clearingId, participantId);
            if (validClearing == null || validClearing != 1)
                throw new IllegalStateException("configured payer-bank clearing account is unavailable");
        }
        UUID journalId = null;
        if ("CAPTURE".equals(operation)) {
            journalId = UUID.randomUUID();
            int debited = jdbc.update("UPDATE ledger_account SET posted_balance_minor = posted_balance_minor - ?, reserved_balance_minor = reserved_balance_minor - ? WHERE id = ? AND posted_balance_minor >= ? AND reserved_balance_minor >= ?",
                    amountMinor, amountMinor, sourceAccountId, amountMinor, amountMinor);
            if (debited != 1) throw new InsufficientFundsException();
            jdbc.update("UPDATE ledger_account SET posted_balance_minor = posted_balance_minor + ? WHERE id = ?", amountMinor, clearingId);
            jdbc.update("INSERT INTO journal(id,transaction_id,idempotency_key,correlation_id,request_hash) VALUES (?, ?, ?, ?, ?)",
                    journalId, transferId, "qr-capture:" + sha256(idempotencyKey), UUID.randomUUID(), requestHash);
            jdbc.update("INSERT INTO journal_entry(id,journal_id,account_id,amount_minor,direction,currency) VALUES (?, ?, ?, ?, 'DEBIT','USD'), (?, ?, ?, ?, 'CREDIT','USD')",
                    UUID.randomUUID(), journalId, sourceAccountId, amountMinor, UUID.randomUUID(), journalId, clearingId, amountMinor);
        } else {
            int released = jdbc.update("UPDATE ledger_account SET reserved_balance_minor = reserved_balance_minor - ? WHERE id = ? AND reserved_balance_minor >= ?",
                    amountMinor, sourceAccountId, amountMinor);
            if (released != 1) throw new LifecycleConflictException();
        }
        jdbc.update("UPDATE balance_reservation SET status = ? WHERE transfer_id = ? AND status = 'ACTIVE'",
                "CAPTURE".equals(operation) ? "CAPTURED" : "RELEASED", transferId);
        UUID operationId = UUID.randomUUID();
        String evidenceKind = "CAPTURE".equals(operation) ? "CENTRAL_SETTLEMENT" : "CENTRAL_TERMINAL";
        jdbc.update("INSERT INTO qr_reservation_operation(id,transfer_id,reservation_id,customer_id,source_participant_id,operation_type,idempotency_key,request_hash,result_status,evidence_kind,evidence_reference,evidence_hash,central_status,central_journal_id,bank_journal_id,clearing_account_id) "
                        + "SELECT ?, ?, ?, customer_id, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ? FROM qr_reservation_operation WHERE transfer_id = ? AND operation_type = 'RESERVE'",
                operationId, transferId, reservation.reservationId(), sourceParticipantId, operation, idempotencyKey,
                requestHash, "CAPTURE".equals(operation) ? "CAPTURED" : "RELEASED", evidenceKind, evidenceReference, evidenceHash,
                centralStatus, centralJournalId, journalId, clearingId, transferId);
        return new LifecycleResult(transferId, reservation.reservationId(), operation, operationId, journalId, false);
    }

    private StoredLifecycle lifecycle(UUID transferId, String operation) {
        List<StoredLifecycle> rows = jdbc.query("SELECT id, reservation_id, idempotency_key, request_hash, bank_journal_id, clearing_account_id FROM qr_reservation_operation WHERE transfer_id = ? AND operation_type = ?",
                (rs, row) -> new StoredLifecycle(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), rs.getObject(6, UUID.class)), transferId, operation);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private String lifecycleHash(UUID participant, UUID transfer, UUID account, long amount, String currency,
                                 String protocol, String fingerprint, String operation, String status,
                                 UUID evidence, UUID journal, String evidenceHash, UUID clearing) {
        return sha256(String.join("\n", participant.toString(), transfer.toString(), account.toString(), Long.toString(amount),
                currency, protocol, fingerprint, operation, status, evidence.toString(), journal == null ? "" : journal.toString(), evidenceHash,
                clearing == null ? "" : clearing.toString()));
    }

    private static String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException("could not hash QR lifecycle identity", e); }
    }

    private record StoredLifecycle(UUID operationId, UUID reservationId, String idempotencyKey, String requestHash, UUID journalId, UUID clearingAccountId) { }
    public record LifecycleResult(UUID transferId, UUID reservationId, String operation, UUID operationId, UUID journalId, boolean replayed) { }
    public static final class LifecycleConflictException extends RuntimeException { }


    @Transactional
    public ReservationResult reserve(String participantId, UUID sourceParticipantId, String customerToken,
                                     UUID transferId, UUID sourceAccountId, long amountMinor, String currency,
                                     String protocolVersion, String paymentFingerprint, String idempotencyKey) {
        if (participantId == null || participantId.isBlank() || sourceParticipantId == null)
            throw new IllegalStateException("participant configuration is missing");
        if (customerToken == null || customerToken.isBlank()) throw new SecurityException("customer bearer is required");
        validateRequest(participantId, sourceParticipantId, transferId, sourceAccountId,
                amountMinor, currency, protocolVersion, paymentFingerprint, idempotencyKey);

        UUID customerId = jdbc.query("SELECT id FROM public_customer WHERE participant_id=? AND api_token_hash=?",
                (rs, row) -> rs.getObject(1, UUID.class), participantId, JdbcPublicAccountService.hashToken(customerToken))
                .stream().findFirst().orElseThrow(JdbcPublicAccountService.AccountNotAccessibleException::new);
        return reserveForCustomer(participantId, sourceParticipantId, customerId, transferId, sourceAccountId,
                amountMinor, currency, protocolVersion, paymentFingerprint, idempotencyKey);
    }

    @Transactional
    public ReservationResult reserveForCustomer(String participantId, UUID sourceParticipantId, UUID customerId,
                                     UUID transferId, UUID sourceAccountId, long amountMinor, String currency,
                                     String protocolVersion, String paymentFingerprint, String idempotencyKey) {
        if (customerId == null) throw new SecurityException("customer identity is required");
        validateRequest(participantId, sourceParticipantId, transferId, sourceAccountId,
                amountMinor, currency, protocolVersion, paymentFingerprint, idempotencyKey);
        lockTransfer(transferId);
        CustomerAccount account = ownedAccountByCustomer(participantId, customerId, sourceAccountId);
        if (!"USD".equalsIgnoreCase(currency) || !account.currency().equalsIgnoreCase(currency)) {
            throw new IllegalArgumentException("currency must match the customer source account");
        }
        String requestHash = requestHash(sourceParticipantId, transferId, sourceAccountId, amountMinor,
                currency.toUpperCase(Locale.ROOT), protocolVersion, paymentFingerprint);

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

    private CustomerAccount ownedAccountByCustomer(String participantId, UUID customerId, UUID sourceAccountId) {
        List<CustomerAccount> rows = jdbc.query(
                "SELECT c.id, a.currency, a.posted_balance_minor, a.reserved_balance_minor "
                        + "FROM ledger_account a JOIN public_customer c ON c.id = a.customer_id "
                        + "WHERE a.id = ? AND a.participant_id = ? AND c.participant_id = ? AND c.id = ? FOR UPDATE OF a",
                (rs, row) -> new CustomerAccount(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getLong(3), rs.getLong(4)), sourceAccountId, participantId, participantId, customerId);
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
                        + "o.customer_id, o.source_participant_id, o.idempotency_key, o.request_hash, r.protocol_version, r.payment_fingerprint "
                        + "FROM balance_reservation r JOIN qr_reservation_operation o ON o.reservation_id = r.id "
                        + "WHERE r.transfer_id = ? AND o.operation_type = 'RESERVE'",
                (rs, row) -> new StoredReservation(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getLong(4), rs.getString(5), rs.getString(6),
                        rs.getObject(7, UUID.class), rs.getObject(8, UUID.class), rs.getString(9), rs.getString(10),
                        rs.getString(11), rs.getString(12)),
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

    private void validateRequest(String participantId, UUID sourceParticipantId,
                                 UUID transferId, UUID sourceAccountId, long amountMinor, String currency,
                                 String protocolVersion, String paymentFingerprint, String idempotencyKey) {
        if (participantId == null || participantId.isBlank() || sourceParticipantId == null) {
            throw new IllegalStateException("participant configuration is missing");
        }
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
                                     String idempotencyKey, String requestHash, String protocolVersion,
                                     String paymentFingerprint) {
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
