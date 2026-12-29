package com.cholopay.bankcore.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;

@Service
public class SandboxFundingService {
    public static final long MAX_AMOUNT_MINOR = 100_000;
    private static final UUID FUNDING_ACCOUNT_ID = UUID.fromString("00000000-0000-4000-8000-000000000025");
    private final JdbcTemplate jdbc;
    private final String participantId;

    public SandboxFundingService(JdbcTemplate jdbc,
                                 @Value("${cholopay.participant-id:}") String participantId) {
        this.jdbc = jdbc;
        this.participantId = participantId;
    }

    @Transactional
    public Receipt fund(UUID accountId, long amountMinor, String idempotencyKey) {
        if (participantId == null || participantId.isBlank())
            throw new IllegalStateException("el participante bancario no está configurado");
        if (accountId == null || accountId.equals(FUNDING_ACCOUNT_ID))
            throw new IllegalArgumentException("la cuenta de destino no es válida");
        if (amountMinor <= 0 || amountMinor > MAX_AMOUNT_MINOR)
            throw new IllegalArgumentException("amount_minor debe estar entre 1 y 100000");
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 128)
            throw new IllegalArgumentException("Idempotency-Key debe tener entre 1 y 128 caracteres");

        String storedKey = "sandbox-funding:" + hash(participantId + ":" + idempotencyKey);
        String requestHash = hash("sandbox-funding-v1:" + participantId + ":" + accountId + ":"
                + amountMinor + ":USD");
        jdbc.query("SELECT pg_advisory_xact_lock(hashtext(?))", rs -> { rs.next(); return null; }, storedKey);

        ExistingJournal existing = jdbc.query(
                "SELECT id, transaction_id, request_hash FROM journal WHERE idempotency_key = ? FOR UPDATE",
                (rs, row) -> new ExistingJournal(rs.getObject("id", UUID.class),
                        rs.getObject("transaction_id", UUID.class), rs.getString("request_hash")), storedKey)
                .stream().findFirst().orElse(null);
        if (existing != null) {
            if (!requestHash.equals(existing.requestHash())) throw new IdempotencyConflictException();
            return new Receipt(existing.transactionId(), existing.journalId(), accountId, amountMinor,
                    "USD", "APPLIED", true);
        }

        List<UUID> orderedIds = List.of(FUNDING_ACCOUNT_ID, accountId).stream().sorted().toList();
        List<LedgerAccount> accounts = jdbc.query("""
                        SELECT id, owner_ref, participant_id, customer_id, currency,
                               posted_balance_minor, reserved_balance_minor, restricted
                        FROM ledger_account WHERE id IN (?, ?) ORDER BY id FOR UPDATE
                        """,
                (rs, row) -> new LedgerAccount(rs.getObject("id", UUID.class), rs.getString("owner_ref"),
                        rs.getString("participant_id"), rs.getObject("customer_id", UUID.class),
                        rs.getString("currency"), rs.getLong("posted_balance_minor"),
                        rs.getLong("reserved_balance_minor"), rs.getBoolean("restricted")),
                orderedIds.get(0), orderedIds.get(1));
        if (accounts.size() != 2) throw new AccountNotAvailableException();

        LedgerAccount funding = accounts.stream().filter(account -> account.id().equals(FUNDING_ACCOUNT_ID))
                .findFirst().orElse(null);
        LedgerAccount destination = accounts.stream().filter(account -> account.id().equals(accountId))
                .findFirst().orElse(null);
        if (funding == null || !"system:sandbox-funding-pool".equals(funding.ownerRef())
                || !participantId.equals(funding.participantId()) || funding.customerId() != null
                || !"USD".equals(funding.currency()) || funding.restricted())
            throw new IllegalStateException("el fondo sandbox no está disponible");
        if (destination == null || destination.customerId() == null
                || !participantId.equals(destination.participantId())
                || !"USD".equals(destination.currency()) || destination.restricted())
            throw new AccountNotAvailableException();
        if (funding.postedMinor() - funding.reservedMinor() < amountMinor)
            throw new InsufficientSandboxFundsException();

        int debited = jdbc.update("""
                        UPDATE ledger_account SET posted_balance_minor = posted_balance_minor - ?
                        WHERE id = ? AND restricted = FALSE
                          AND posted_balance_minor - reserved_balance_minor >= ?
                        """, amountMinor, FUNDING_ACCOUNT_ID, amountMinor);
        if (debited != 1) throw new InsufficientSandboxFundsException();
        int credited = jdbc.update("""
                        UPDATE ledger_account SET posted_balance_minor = posted_balance_minor + ?
                        WHERE id = ? AND restricted = FALSE AND posted_balance_minor <= ?
                        """, amountMinor, accountId, Long.MAX_VALUE - amountMinor);
        if (credited != 1) throw new IllegalStateException("el saldo de destino excede el límite permitido");

        UUID transactionId = UUID.randomUUID();
        UUID journalId = UUID.randomUUID();
        jdbc.update("INSERT INTO journal(id, transaction_id, idempotency_key, correlation_id, request_hash) VALUES (?, ?, ?, ?, ?)",
                journalId, transactionId, storedKey, UUID.randomUUID(), requestHash);
        jdbc.update("""
                        INSERT INTO journal_entry(id, journal_id, account_id, amount_minor, direction, currency)
                        VALUES (?, ?, ?, ?, 'DEBIT', 'USD'), (?, ?, ?, ?, 'CREDIT', 'USD')
                        """, UUID.randomUUID(), journalId, FUNDING_ACCOUNT_ID, amountMinor,
                UUID.randomUUID(), journalId, accountId, amountMinor);
        return new Receipt(transactionId, journalId, accountId, amountMinor, "USD", "APPLIED", false);
    }

    private static String hash(String value) {
        try {
            return java.util.HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("no se pudo crear la huella de fondeo", e);
        }
    }

    private record LedgerAccount(UUID id, String ownerRef, String participantId, UUID customerId,
                                 String currency, long postedMinor, long reservedMinor, boolean restricted) {}
    private record ExistingJournal(UUID journalId, UUID transactionId, String requestHash) {}

    public record Receipt(@JsonProperty("transaction_id") UUID transactionId,
                          @JsonProperty("journal_id") UUID journalId,
                          @JsonProperty("account_id") UUID accountId,
                          @JsonProperty("amount_minor") long amountMinor,
                          String currency, String state, boolean replayed) {}

    public static final class AccountNotAvailableException extends RuntimeException {
        public AccountNotAvailableException() { super("la cuenta de destino no está disponible"); }
    }

    public static final class InsufficientSandboxFundsException extends RuntimeException {
        public InsufficientSandboxFundsException() { super("el fondo sandbox no tiene saldo suficiente"); }
    }

    public static final class IdempotencyConflictException extends RuntimeException {
        public IdempotencyConflictException() { super("la clave de idempotencia ya se usó con otra solicitud"); }
    }
}