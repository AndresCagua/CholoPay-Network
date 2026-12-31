package com.cholopay.bankcore.service;

import com.cholopay.bankcore.service.PublicAccountService.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/** Proyección pública de solo lectura, limitada a la cuenta del cliente autenticado. */
@Service
public class JdbcPublicLedgerService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    public JdbcPublicLedgerService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public PublicAccountService.PublicLedgerPage<PublicAccountService.PublicMovement> movements(String participantId, String customerToken, UUID accountId, int limit, String cursor) {
        verifyAccount(participantId, customerToken, accountId);
        Cursor after = decode(cursor, accountId, "movements");
        List<PublicMovement> rows = jdbc.query("SELECT e.id, e.journal_id, e.account_id, e.amount_minor, e.direction, e.currency, e.created_at " +
                        "FROM journal_entry e JOIN ledger_account a ON a.id=e.account_id JOIN public_customer c ON c.id=a.customer_id " +
                        "WHERE e.account_id=? AND c.participant_id=? AND c.api_token_hash=? " +
                        (after == null ? "" : "AND (e.created_at,e.id) < (?,?) ") +
                        "ORDER BY e.created_at DESC, e.id DESC LIMIT ?",
                (rs, row) -> new PublicMovement(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                        rs.getLong(4), rs.getString(5), rs.getString(6), rs.getTimestamp(7).toInstant()),
                parameters(accountId, participantId, tokenHash(customerToken), after, limit));
        return page(rows, limit, row -> new Cursor(row.createdAt(), row.id(), accountId, "movements"));
    }

    public PublicAccountService.PublicLedgerPage<PublicAccountService.PublicJournal> journals(String participantId, String customerToken, UUID accountId, int limit, String cursor) {
        verifyAccount(participantId, customerToken, accountId);
        Cursor after = decode(cursor, accountId, "journals");
        List<PublicJournal> rows = jdbc.query("SELECT j.id,j.transaction_id,j.idempotency_key,j.correlation_id,j.created_at " +
                        "FROM journal j JOIN journal_entry e ON e.journal_id=j.id JOIN ledger_account a ON a.id=e.account_id JOIN public_customer c ON c.id=a.customer_id " +
                        "WHERE e.account_id=? AND c.participant_id=? AND c.api_token_hash=? " +
                        (after == null ? "" : "AND (j.created_at,j.id) < (?,?) ") +
                        "GROUP BY j.id,j.transaction_id,j.idempotency_key,j.correlation_id,j.created_at " +
                        "ORDER BY j.created_at DESC,j.id DESC LIMIT ?",
                (rs, row) -> readJournal(accountId, rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, UUID.class), rs.getTimestamp(5).toInstant()),
                parameters(accountId, participantId, tokenHash(customerToken), after, limit));
        return page(rows, limit, row -> new Cursor(row.createdAt(), row.id(), accountId, "journals"));
    }

    public PublicLedgerPage<PublicMovement> movements(String participantId, UUID customerId, UUID accountId, int limit, String cursor) {
        verifyAccount(participantId, customerId, accountId);
        Cursor after = decode(cursor, accountId, "movements");
        List<PublicMovement> rows = jdbc.query("SELECT e.id, e.journal_id, e.account_id, e.amount_minor, e.direction, e.currency, e.created_at " +
                        "FROM journal_entry e JOIN ledger_account a ON a.id=e.account_id JOIN public_customer c ON c.id=a.customer_id " +
                        "WHERE e.account_id=? AND c.participant_id=? AND c.id=? " +
                        (after == null ? "" : "AND (e.created_at,e.id) < (?,?) ") +
                        "ORDER BY e.created_at DESC, e.id DESC LIMIT ?",
                (rs, row) -> new PublicMovement(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                        rs.getLong(4), rs.getString(5), rs.getString(6), rs.getTimestamp(7).toInstant()),
                customerParameters(accountId, participantId, customerId, after, limit));
        return page(rows, limit, row -> new Cursor(row.createdAt(), row.id(), accountId, "movements"));
    }

    public PublicLedgerPage<PublicJournal> journals(String participantId, UUID customerId, UUID accountId, int limit, String cursor) {
        verifyAccount(participantId, customerId, accountId);
        Cursor after = decode(cursor, accountId, "journals");
        List<PublicJournal> rows = jdbc.query("SELECT j.id,j.transaction_id,j.idempotency_key,j.correlation_id,j.created_at " +
                        "FROM journal j JOIN journal_entry e ON e.journal_id=j.id JOIN ledger_account a ON a.id=e.account_id JOIN public_customer c ON c.id=a.customer_id " +
                        "WHERE e.account_id=? AND c.participant_id=? AND c.id=? " +
                        (after == null ? "" : "AND (j.created_at,j.id) < (?,?) ") +
                        "GROUP BY j.id,j.transaction_id,j.idempotency_key,j.correlation_id,j.created_at " +
                        "ORDER BY j.created_at DESC,j.id DESC LIMIT ?",
                (rs, row) -> readJournal(accountId, rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getObject(4, UUID.class), rs.getTimestamp(5).toInstant()),
                customerParameters(accountId, participantId, customerId, after, limit));
        return page(rows, limit, row -> new Cursor(row.createdAt(), row.id(), accountId, "journals"));
    }

    public PublicLedgerPage<PublicTransfer> transfers(String participantId, UUID customerId, UUID accountId, int limit, String cursor) {
        verifyAccount(participantId, customerId, accountId);
        Cursor after = decode(cursor, accountId, "transfers");
        List<PublicTransfer> rows = jdbc.query("SELECT j.transaction_id, j.id, " +
                        "CASE WHEN e.direction='DEBIT' THEN e.account_id ELSE peer.account_id END, " +
                        "CASE WHEN e.direction='CREDIT' THEN e.account_id ELSE peer.account_id END, " +
                        "e.amount_minor, e.currency, e.direction, j.created_at " +
                        "FROM journal j JOIN journal_entry e ON e.journal_id=j.id AND e.account_id=? " +
                        "JOIN ledger_account a ON a.id=e.account_id JOIN public_customer c ON c.id=a.customer_id " +
                        "JOIN journal_entry peer ON peer.journal_id=j.id AND peer.id<>e.id " +
                        "JOIN ledger_account peer_account ON peer_account.id=peer.account_id " +
                        "WHERE c.participant_id=? AND c.id=? " +
                        "AND j.idempotency_key LIKE ('public:' || c.participant_id || ':' || c.id::text || ':%') " +
                        "AND e.direction IN ('DEBIT','CREDIT') AND peer.direction<>e.direction " +
                        "AND peer.amount_minor=e.amount_minor AND peer.currency=e.currency " +
                        "AND peer_account.customer_id=c.id AND peer_account.participant_id=c.participant_id " +
                        "AND (SELECT COUNT(*) FROM journal_entry all_entries WHERE all_entries.journal_id=j.id)=2 " +
                        (after == null ? "" : "AND (j.created_at,j.id) < (?,?) ") +
                        "ORDER BY j.created_at DESC,j.id DESC LIMIT ?",
                (rs, row) -> new PublicTransfer(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getLong(5), rs.getString(6),
                        rs.getString(7), "COMPLETED", rs.getTimestamp(8).toInstant()),
                customerParameters(accountId, participantId, customerId, after, limit));
        return transferPage(rows, limit, accountId);
    }

    public PublicLedgerPage<PublicTransfer> transfers(String participantId, String customerToken, UUID accountId, int limit, String cursor) {
        verifyAccount(participantId, customerToken, accountId);
        Cursor after = decode(cursor, accountId, "transfers");
        List<PublicTransfer> rows = jdbc.query("SELECT j.transaction_id, j.id, " +
                        "CASE WHEN e.direction='DEBIT' THEN e.account_id ELSE peer.account_id END, " +
                        "CASE WHEN e.direction='CREDIT' THEN e.account_id ELSE peer.account_id END, " +
                        "e.amount_minor, e.currency, e.direction, j.created_at " +
                        "FROM journal j " +
                        "JOIN journal_entry e ON e.journal_id=j.id AND e.account_id=? " +
                        "JOIN ledger_account a ON a.id=e.account_id " +
                        "JOIN public_customer c ON c.id=a.customer_id " +
                        "JOIN journal_entry peer ON peer.journal_id=j.id AND peer.id<>e.id " +
                        "JOIN ledger_account peer_account ON peer_account.id=peer.account_id " +
                        "WHERE c.participant_id=? AND c.api_token_hash=? " +
                        "AND j.idempotency_key LIKE ('public:' || c.participant_id || ':' || c.id::text || ':%') " +
                        "AND e.direction IN ('DEBIT','CREDIT') AND peer.direction<>e.direction " +
                        "AND peer.amount_minor=e.amount_minor AND peer.currency=e.currency " +
                        "AND peer_account.customer_id=c.id AND peer_account.participant_id=c.participant_id " +
                        "AND (SELECT COUNT(*) FROM journal_entry all_entries WHERE all_entries.journal_id=j.id)=2 " +
                        (after == null ? "" : "AND (j.created_at,j.id) < (?,?) ") +
                        "ORDER BY j.created_at DESC,j.id DESC LIMIT ?",
                (rs, row) -> new PublicTransfer(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getLong(5), rs.getString(6),
                        rs.getString(7), "COMPLETED", rs.getTimestamp(8).toInstant()),
                parameters(accountId, participantId, tokenHash(customerToken), after, limit));
        return transferPage(rows, limit, accountId);
    }

    private PublicJournal readJournal(UUID accountId, UUID id, UUID transactionId, String key, UUID correlationId, Instant createdAt) {
        List<PublicJournalEntry> entries = jdbc.query("SELECT account_id,amount_minor,direction,currency FROM journal_entry WHERE journal_id=? AND account_id=? ORDER BY id",
                (rs, row) -> new PublicJournalEntry(rs.getObject(1, UUID.class), rs.getLong(2), rs.getString(3), rs.getString(4)), id, accountId);
        return new PublicJournal(id, transactionId, key, correlationId, entries, createdAt);
    }

    private void verifyAccount(String participantId, UUID customerId, UUID accountId) {
        if (customerId == null) throw new SecurityException("invalid customer identity");
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM ledger_account a JOIN public_customer c ON c.id=a.customer_id WHERE a.id=? AND c.participant_id=? AND c.id=?", Integer.class, accountId, participantId, customerId);
        if (count == null || count == 0) throw new AccountNotAccessibleException();
    }

    private Object[] customerParameters(UUID accountId, String participant, UUID customerId, Cursor after, int limit) {
        List<Object> p = new ArrayList<>(List.of(accountId, participant, customerId));
        if (after != null) { p.add(java.sql.Timestamp.from(after.createdAt)); p.add(after.id); }
        p.add(limit + 1);
        return p.toArray();
    }

    private void verifyAccount(String participantId, String token, UUID accountId) {
        if (token == null || token.isBlank()) throw new SecurityException("invalid customer token");
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM ledger_account a JOIN public_customer c ON c.id=a.customer_id WHERE a.id=? AND c.participant_id=? AND c.api_token_hash=?", Integer.class, accountId, participantId, tokenHash(token));
        if (count == null || count == 0) throw new AccountNotAccessibleException();
    }

    private String tokenHash(String token) { return JdbcPublicAccountService.hashToken(token); }
    private Object[] parameters(UUID accountId, String participant, String tokenHash, Cursor after, int limit) {
        List<Object> p = new ArrayList<>(List.of(accountId, participant, tokenHash));
        if (after != null) { p.add(java.sql.Timestamp.from(after.createdAt)); p.add(after.id); }
        p.add(limit + 1);
        return p.toArray();
    }
    private PublicLedgerPage<PublicTransfer> transferPage(List<PublicTransfer> rows, int limit, UUID accountId) {
        if (rows.size() <= limit) return new PublicLedgerPage<>(rows, null);
        PublicTransfer last = rows.get(limit - 1);
        Cursor cursor = new Cursor(last.createdAt(), last.journalId(), accountId, "transfers");
        try {
            byte[] bytes = json.writeValueAsBytes(java.util.Map.of("created_at", cursor.createdAt.toString(), "id", cursor.id,
                    "account_id", cursor.accountId, "scope", cursor.scope));
            return new PublicLedgerPage<>(rows.subList(0, limit), Base64.getUrlEncoder().withoutPadding().encodeToString(bytes));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    private <T> PublicLedgerPage<T> page(List<T> rows, int limit, java.util.function.Function<T, Cursor> cursor) {
        if (rows.size() <= limit) return new PublicLedgerPage<>(rows, null);
        T last = rows.get(limit - 1);
        return new PublicLedgerPage<>(rows.subList(0, limit), encode(cursor.apply(last)));
    }
    private Cursor decode(String value, UUID accountId, String kind) {
        if (value == null || value.isBlank()) return null;
        try {
            JsonNode n = json.readTree(new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8));
            Cursor c = new Cursor(Instant.parse(n.path("created_at").asText()), UUID.fromString(n.path("id").asText()), UUID.fromString(n.path("account_id").asText()), n.path("scope").asText());
            if (!accountId.equals(c.accountId) || !kind.equals(c.scope)) throw new InvalidCursorException();
            return c;
        } catch (Exception e) { throw new InvalidCursorException(); }
    }
    private String encode(Cursor c) {
        try { return Base64.getUrlEncoder().withoutPadding().encodeToString(json.writeValueAsBytes(java.util.Map.of("created_at", c.createdAt.toString(), "id", c.id, "account_id", c.accountId, "scope", c.scope))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    public static class AccountNotAccessibleException extends RuntimeException {}
    public static class InvalidCursorException extends RuntimeException {}
    private record Cursor(Instant createdAt, UUID id, UUID accountId, String scope) {}
}
