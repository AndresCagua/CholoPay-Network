package com.cholopay.bankcore.service;

import com.cholopay.bankcore.domain.Journal;
import com.cholopay.bankcore.domain.LedgerEntry;
import com.cholopay.bankcore.domain.OutboxEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;

@Service
public class JdbcInternalTransferService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    public JdbcInternalTransferService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional
    public Journal transferForCustomer(String participantId, String customerToken, UUID sourceId, UUID destinationId,
                                       long amountMinor, String currency, String idempotencyKey, UUID correlationId) {
        if (participantId == null || participantId.isBlank() || customerToken == null || customerToken.isBlank()) {
            throw new SecurityException("la autorización del cliente no es válida");
        }
        if (sourceId == null || destinationId == null) throw new IllegalArgumentException("las cuentas son obligatorias");
        if (!"USD".equals(currency)) throw new IllegalArgumentException("la moneda debe ser USD");
        if (sourceId.equals(destinationId)) throw new IllegalArgumentException("el origen y el destino deben ser distintos");
        String tokenHash = JdbcPublicAccountService.hashToken(customerToken);
        UUID customerId = jdbc.query("""
                SELECT c.id FROM public_customer c
                WHERE c.participant_id = ? AND c.api_token_hash = ?
                """, (rs, row) -> rs.getObject(1, UUID.class), participantId, tokenHash).stream().findFirst().orElse(null);
        Integer owned = jdbc.queryForObject("""
                SELECT COUNT(*) FROM ledger_account a
                JOIN public_customer c ON c.id = a.customer_id
                WHERE a.id IN (?, ?) AND c.participant_id = ? AND c.api_token_hash = ?
                """, Integer.class, sourceId, destinationId, participantId, tokenHash);
        if (customerId == null || owned == null || owned != 2) throw new JdbcPublicAccountService.AccountNotAccessibleException();
        return transfer(sourceId, destinationId, amountMinor, idempotencyKey, correlationId,
                "public:" + participantId + ":" + customerId);
    }

    /** Executes an owner-bound same-bank QR payment without an inter-network outbox event. */
    /** Executes a same-bank transfer for an OIDC-resolved customer while preserving the legacy idempotency namespace. */
    @Transactional
    public Journal transferForCustomerId(String participantId, UUID customerId, UUID sourceId, UUID destinationId,
                                         long amountMinor, String currency, String idempotencyKey, UUID correlationId) {
        if (participantId == null || participantId.isBlank() || customerId == null)
            throw new SecurityException("la autorización del cliente no es válida");
        if (sourceId == null || destinationId == null) throw new IllegalArgumentException("las cuentas son obligatorias");
        if (!"USD".equals(currency)) throw new IllegalArgumentException("la moneda debe ser USD");
        if (sourceId.equals(destinationId)) throw new IllegalArgumentException("el origen y el destino deben ser distintos");
        Integer owned = jdbc.queryForObject("""
                SELECT COUNT(*) FROM ledger_account a
                JOIN public_customer c ON c.id = a.customer_id
                WHERE a.id IN (?, ?) AND c.id = ? AND c.participant_id = ? AND a.participant_id = ?
                """, Integer.class, sourceId, destinationId, customerId, participantId, participantId);
        if (owned == null || owned != 2) throw new JdbcPublicAccountService.AccountNotAccessibleException();
        return transfer(sourceId, destinationId, amountMinor, idempotencyKey, correlationId,
                "public:" + participantId + ":" + customerId);
    }

    @Transactional
    public Journal transferQrLocal(String participantId, String customerToken, UUID sourceId, UUID destinationId,
                                   long amountMinor, String currency, String idempotencyKey,
                                   UUID correlationId, String paymentFingerprint) {
        if (participantId == null || participantId.isBlank() || customerToken == null || customerToken.isBlank())
            throw new SecurityException("la autorización del cliente no es válida");
        UUID customerId = jdbc.query("SELECT id FROM public_customer WHERE participant_id = ? AND api_token_hash = ?",
                (rs, row) -> rs.getObject("id", UUID.class), participantId,
                JdbcPublicAccountService.hashToken(customerToken)).stream().findFirst().orElse(null);
        if (customerId == null) throw new SecurityException("la autorización del cliente no es válida");
        return transferQrLocalForCustomer(participantId, customerId, sourceId, destinationId, amountMinor,
                currency, idempotencyKey, correlationId, paymentFingerprint);
    }

    @Transactional
    public Journal transferQrLocalForCustomer(String participantId, UUID customerId, UUID sourceId, UUID destinationId,
                                   long amountMinor, String currency, String idempotencyKey,
                                   UUID correlationId, String paymentFingerprint) {
        if (participantId == null || participantId.isBlank() || customerId == null)
            throw new SecurityException("la autorización del cliente no es válida");
        if (sourceId == null || destinationId == null) throw new IllegalArgumentException("las cuentas son obligatorias");
        if (sourceId.equals(destinationId)) throw new IllegalArgumentException("el origen y el destino deben ser distintos");
        if (amountMinor <= 0) throw new IllegalArgumentException("amount_minor debe ser positivo");
        if (!"USD".equals(currency)) throw new IllegalArgumentException("la moneda debe ser USD");
        if (idempotencyKey == null || idempotencyKey.isBlank()) throw new IllegalArgumentException("se requiere la clave de idempotencia");
        if (paymentFingerprint == null || !paymentFingerprint.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("la huella de pago QR no es válida");
        Integer ownedSource = jdbc.queryForObject("SELECT COUNT(*) FROM ledger_account a JOIN public_customer c ON c.id=a.customer_id "
                + "WHERE a.id=? AND c.id=? AND c.participant_id=? AND a.participant_id=?", Integer.class,
                sourceId, customerId, participantId, participantId);
        if (ownedSource == null || ownedSource != 1) throw new SecurityException("la autorización del cliente no es válida");

        String requestHash = hash("qr-local-v1:" + participantId + ":" + sourceId + ":" + destinationId
                + ":" + amountMinor + ":" + currency + ":" + paymentFingerprint);
        // Serialize the same idempotency key even when concurrent requests name different accounts.
        jdbc.query("SELECT pg_advisory_xact_lock(hashtext(?))", rs -> { rs.next(); return null; }, idempotencyKey);
        ExistingJournal existing = jdbc.query("SELECT transaction_id, request_hash FROM journal WHERE idempotency_key = ? FOR UPDATE",
                (rs, row) -> new ExistingJournal(rs.getObject("transaction_id", UUID.class), rs.getString("request_hash")), idempotencyKey)
                .stream().findFirst().orElse(null);
        if (existing != null) {
            if (!requestHash.equals(existing.requestHash()) && !legacyQrJournalMatches(existing.transactionId(), sourceId, destinationId, amountMinor))
                throw new InternalTransferService.IdempotencyConflictException();
            return readJournal(existing.transactionId());
        }

        List<UUID> ordered = List.of(sourceId, destinationId).stream().sorted().toList();
        List<QrAccount> accounts = jdbc.query(
                "SELECT id, participant_id, customer_id, currency FROM ledger_account WHERE id IN (?, ?) ORDER BY id FOR UPDATE",
                (rs, row) -> new QrAccount(rs.getObject("id", UUID.class), rs.getString("participant_id"),
                        rs.getObject("customer_id", UUID.class), rs.getString("currency")), ordered.get(0), ordered.get(1));
        if (accounts.size() != 2) throw new QrDestinationUnavailableException();
        QrAccount sourceAccount = accounts.stream().filter(account -> account.id().equals(sourceId)).findFirst().orElse(null);
        QrAccount destinationAccount = accounts.stream().filter(account -> account.id().equals(destinationId)).findFirst().orElse(null);
        if (sourceAccount == null || !participantId.equals(sourceAccount.participantId())
                || !customerId.equals(sourceAccount.customerId()))
            throw new SecurityException("la autorización del cliente no es válida");
        if (destinationAccount == null || !participantId.equals(destinationAccount.participantId())
                || !"USD".equals(destinationAccount.currency()) || !"USD".equals(sourceAccount.currency()))
            throw new QrDestinationUnavailableException();

        Balance source = balance(sourceId);
        Balance destination = balance(destinationId);
        if (source == null || destination == null) throw new QrDestinationUnavailableException();
        if (source.postedMinor() - source.reservedMinor() < amountMinor)
            throw new IllegalStateException("fondos disponibles insuficientes");

        UUID transactionId = UUID.randomUUID();
        UUID journalId = UUID.randomUUID();
        int debited = jdbc.update("UPDATE ledger_account SET posted_balance_minor = posted_balance_minor - ? WHERE id = ? AND posted_balance_minor - reserved_balance_minor >= ?",
                amountMinor, sourceId, amountMinor);
        if (debited != 1) throw new IllegalStateException("fondos disponibles insuficientes");
        jdbc.update("UPDATE ledger_account SET posted_balance_minor = posted_balance_minor + ? WHERE id = ?", amountMinor, destinationId);
        jdbc.update("INSERT INTO balance_reservation(id, account_id, transfer_id, amount_minor, status, request_hash, currency) VALUES (?, ?, ?, ?, 'CAPTURED', ?, ?)",
                UUID.randomUUID(), sourceId, transactionId, amountMinor, requestHash, currency);
        jdbc.update("INSERT INTO journal(id, transaction_id, idempotency_key, correlation_id, request_hash) VALUES (?, ?, ?, ?, ?)",
                journalId, transactionId, idempotencyKey, correlationId, requestHash);
        jdbc.update("INSERT INTO journal_entry(id, journal_id, account_id, amount_minor, direction, currency) VALUES (?, ?, ?, ?, 'DEBIT', ?), (?, ?, ?, ?, 'CREDIT', ?)",
                UUID.randomUUID(), journalId, sourceId, amountMinor, currency,
                UUID.randomUUID(), journalId, destinationId, amountMinor, currency);
        return new Journal(journalId, transactionId, idempotencyKey, correlationId,
                List.of(new LedgerEntry(sourceId, amountMinor, LedgerEntry.Direction.DEBIT, currency),
                        new LedgerEntry(destinationId, amountMinor, LedgerEntry.Direction.CREDIT, currency)), Instant.now());
    }

    private boolean legacyQrJournalMatches(UUID transactionId, UUID sourceId, UUID destinationId, long amountMinor) {
        Integer debit = jdbc.queryForObject("SELECT COUNT(*) FROM journal_entry e JOIN journal j ON j.id=e.journal_id WHERE j.transaction_id=? AND e.account_id=? AND e.amount_minor=? AND e.direction='DEBIT'", Integer.class, transactionId, sourceId, amountMinor);
        Integer credit = jdbc.queryForObject("SELECT COUNT(*) FROM journal_entry e JOIN journal j ON j.id=e.journal_id WHERE j.transaction_id=? AND e.account_id=? AND e.amount_minor=? AND e.direction='CREDIT'", Integer.class, transactionId, destinationId, amountMinor);
        return debit != null && debit == 1 && credit != null && credit == 1;
    }

    public static final class QrDestinationUnavailableException extends RuntimeException {
        public QrDestinationUnavailableException() { super("la cuenta receptora no está disponible"); }
    }

    @Transactional
    public Journal transfer(UUID sourceId, UUID destinationId, long amountMinor, String idempotencyKey, UUID correlationId) {
        return transfer(sourceId, destinationId, amountMinor, idempotencyKey, correlationId, null);
    }

    private Journal transfer(UUID sourceId, UUID destinationId, long amountMinor, String idempotencyKey, UUID correlationId, String namespace) {
        if (amountMinor <= 0) throw new IllegalArgumentException("amount_minor debe ser positivo");
        if (sourceId.equals(destinationId)) throw new IllegalArgumentException("el origen y el destino deben ser distintos");
        String storedKey = namespace == null ? idempotencyKey : namespace + ":" + idempotencyKey;
        // Correlation identifies the trace, not the idempotent operation. Replays with the
        // same key and business payload must return the original journal even if tracing
        // metadata changes or was generated by the caller on retry.
        String requestHash = hash(sourceId + ":" + destinationId + ":" + amountMinor + ":USD");

        List<ExistingJournal> previous = jdbc.query(
                "SELECT transaction_id, request_hash FROM journal WHERE idempotency_key = ?",
                (rs, row) -> new ExistingJournal(rs.getObject("transaction_id", UUID.class), rs.getString("request_hash")), storedKey);
        if (!previous.isEmpty()) {
            if (!requestHash.equals(previous.getFirst().requestHash())) throw new InternalTransferService.IdempotencyConflictException();
            return readJournal(previous.getFirst().transactionId());
        }

        List<UUID> ordered = sourceId.toString().compareTo(destinationId.toString()) < 0
                ? List.of(sourceId, destinationId) : List.of(destinationId, sourceId);
        jdbc.query("SELECT id FROM ledger_account WHERE id IN (?, ?) ORDER BY id FOR UPDATE",
                (org.springframework.jdbc.core.RowMapper<UUID>) (rs, row) -> rs.getObject("id", UUID.class), ordered.get(0), ordered.get(1));
        Balance source = balance(sourceId);
        Balance destination = balance(destinationId);
        if (source == null || destination == null) throw new IllegalArgumentException("cuenta no encontrada");
        if (source.postedMinor() - source.reservedMinor() < amountMinor) throw new IllegalStateException("fondos disponibles insuficientes");

        UUID transactionId = UUID.randomUUID();
        UUID journalId = UUID.randomUUID();
        int debited = jdbc.update("UPDATE ledger_account SET posted_balance_minor = posted_balance_minor - ? WHERE id = ? AND posted_balance_minor - reserved_balance_minor >= ?",
                amountMinor, sourceId, amountMinor);
        if (debited != 1) throw new IllegalStateException("fondos disponibles insuficientes");
        jdbc.update("UPDATE ledger_account SET posted_balance_minor = posted_balance_minor + ? WHERE id = ?", amountMinor, destinationId);
        jdbc.update("INSERT INTO balance_reservation(id, account_id, transfer_id, amount_minor, status) VALUES (?, ?, ?, ?, 'CAPTURED')",
                UUID.randomUUID(), sourceId, transactionId, amountMinor);
        jdbc.update("INSERT INTO journal(id, transaction_id, idempotency_key, correlation_id, request_hash) VALUES (?, ?, ?, ?, ?)",
                journalId, transactionId, storedKey, correlationId, requestHash);
        jdbc.update("INSERT INTO journal_entry(id, journal_id, account_id, amount_minor, direction, currency) VALUES (?, ?, ?, ?, 'DEBIT', 'USD'), (?, ?, ?, ?, 'CREDIT', 'USD')",
                UUID.randomUUID(), journalId, sourceId, amountMinor, UUID.randomUUID(), journalId, destinationId, amountMinor);
        return new Journal(journalId, transactionId, storedKey, correlationId,
                List.of(new LedgerEntry(sourceId, amountMinor, LedgerEntry.Direction.DEBIT, "USD"),
                        new LedgerEntry(destinationId, amountMinor, LedgerEntry.Direction.CREDIT, "USD")), Instant.now());
    }

    @Transactional
    public InterNetworkTransferService.ReservationResult reserveInterNetwork(InterNetworkTransferService.ReservationRequest request) {
        if (request.amountMinor() <= 0) throw new IllegalArgumentException("amount_minor debe ser positivo");
        String requestHash = hash(request.transferId() + ":" + request.sourceAccountId() + ":" + request.sourceParticipantId() + ":" + request.destinationParticipantId() + ":" + request.amountMinor() + ":" + request.currency());
        ExistingReservation existing = jdbc.query("SELECT id, account_id, amount_minor, request_hash FROM balance_reservation WHERE transfer_id = ? FOR UPDATE",
                (rs, row) -> new ExistingReservation(rs.getObject("id", UUID.class), rs.getObject("account_id", UUID.class), rs.getLong("amount_minor"), rs.getString("request_hash")), request.transferId()).stream().findFirst().orElse(null);
        if (existing != null) {
            if (!requestHash.equals(existing.requestHash()) || !existing.accountId().equals(request.sourceAccountId()) || existing.amountMinor() != request.amountMinor()) {
                throw new InternalTransferService.IdempotencyConflictException();
            }
            return new InterNetworkTransferService.ReservationResult(request.transferId(), existing.id(), "FUNDS_RESERVED", true);
        }
        List<UUID> locked = jdbc.query("SELECT id FROM ledger_account WHERE id = ? FOR UPDATE",
                (org.springframework.jdbc.core.RowMapper<UUID>) (rs, row) -> rs.getObject("id", UUID.class), request.sourceAccountId());
        if (locked.isEmpty()) throw new IllegalArgumentException("cuenta no encontrada");
        Balance source = balance(request.sourceAccountId());
        if (source == null) throw new IllegalArgumentException("cuenta no encontrada");
        if (source.postedMinor() - source.reservedMinor() < request.amountMinor()) throw new IllegalStateException("fondos disponibles insuficientes");
        UUID reservationId = UUID.randomUUID();
        jdbc.update("INSERT INTO balance_reservation(id, account_id, transfer_id, amount_minor, status, request_hash, currency) VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?)", reservationId, request.sourceAccountId(), request.transferId(), request.amountMinor(), requestHash, request.currency());
        int reserved = jdbc.update("UPDATE ledger_account SET reserved_balance_minor = reserved_balance_minor + ? WHERE id = ? AND posted_balance_minor - reserved_balance_minor >= ?", request.amountMinor(), request.sourceAccountId(), request.amountMinor());
        if (reserved != 1) throw new IllegalStateException("fondos disponibles insuficientes");
        OutboxEvent event = new OutboxEvent(UUID.randomUUID(), "TRANSFER", request.transferId(), "FUNDS_RESERVED", "1.0", 1,
                Instant.now(), request.correlationId(), request.causationId(), "reservation:" + request.idempotencyKey(),
                "synthetic-" + request.transferId(), new OutboxEvent.Payload(request.transferId(), request.sourceParticipantId(),
                request.destinationParticipantId(), request.amountMinor(), request.currency(), "INTER_NETWORK",
                request.sourceNetworkId(), request.destinationNetworkId()), "");
        jdbc.update("INSERT INTO inter_network_outbox(event_id, aggregate_type, aggregate_id, event_name, schema_version, event_version, occurred_at, correlation_id, causation_id, idempotency_key, trace_id, payload, serialized_envelope, payload_hash) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?)",
                event.eventId(), event.aggregateType(), event.aggregateId(), event.eventName(), event.schemaVersion(), event.version(),
                Timestamp.from(event.occurredAt()), event.correlationId(), event.causationId(), event.idempotencyKey(), event.traceId(),
                event.canonicalJson(), event.canonicalJson(), event.payloadHash());
        return new InterNetworkTransferService.ReservationResult(request.transferId(), reservationId, "FUNDS_RESERVED", false);
    }

    /** Executes the local journal and its inter-network outbox insert in one transaction. */
    @Transactional
    public InterNetworkTransferService.OrderResult transferInterNetwork(InterNetworkTransferService.OrderRequest request) {
        if (request.amountMinor() <= 0) throw new IllegalArgumentException("amount_minor debe ser positivo");
        if (request.sourceAccountId().equals(request.destinationAccountId())) throw new IllegalArgumentException("el origen y el destino deben ser distintos");
        String requestHash = hash(request.sourceAccountId() + ":" + request.destinationAccountId() + ":" + request.sourceParticipantId() + ":" + request.destinationParticipantId() + ":" + request.amountMinor() + ":" + request.currency() + ":" + request.sourceNetworkId() + ":" + request.destinationNetworkId() + ":" + request.correlationId() + ":" + request.causationId() + ":" + request.traceId());
        ExistingJournal existing = jdbc.query("SELECT transaction_id, request_hash FROM journal WHERE idempotency_key = ? FOR UPDATE", (rs, row) -> new ExistingJournal(rs.getObject("transaction_id", UUID.class), rs.getString("request_hash")), request.idempotencyKey()).stream().findFirst().orElse(null);
        if (existing != null) {
            if (!requestHash.equals(existing.requestHash())) throw new InternalTransferService.IdempotencyConflictException();
            OutboxEvent event = readOutbox(existing.transactionId());
            return new InterNetworkTransferService.OrderResult(existing.transactionId(), event.eventId(), event.payloadHash(), "PENDING");
        }
        List<UUID> ordered = List.of(request.sourceAccountId(), request.destinationAccountId()).stream().sorted().toList();
        jdbc.query("SELECT id FROM ledger_account WHERE id IN (?, ?) ORDER BY id FOR UPDATE", (org.springframework.jdbc.core.RowMapper<UUID>) (rs, row) -> rs.getObject("id", UUID.class), ordered.get(0), ordered.get(1));
        Balance source = balance(request.sourceAccountId());
        Balance destination = balance(request.destinationAccountId());
        if (source == null || destination == null) throw new IllegalArgumentException("cuenta no encontrada");
        if (source.postedMinor() - source.reservedMinor() < request.amountMinor()) throw new IllegalStateException("fondos disponibles insuficientes");
        UUID transferId = UUID.randomUUID();
        UUID journalId = UUID.randomUUID();
        jdbc.update("UPDATE ledger_account SET posted_balance_minor = posted_balance_minor - ? WHERE id = ? AND posted_balance_minor - reserved_balance_minor >= ?", request.amountMinor(), request.sourceAccountId(), request.amountMinor());
        jdbc.update("UPDATE ledger_account SET posted_balance_minor = posted_balance_minor + ? WHERE id = ?", request.amountMinor(), request.destinationAccountId());
        jdbc.update("INSERT INTO balance_reservation(id, account_id, transfer_id, amount_minor, status) VALUES (?, ?, ?, ?, 'CAPTURED')", UUID.randomUUID(), request.sourceAccountId(), transferId, request.amountMinor());
        jdbc.update("INSERT INTO journal(id, transaction_id, idempotency_key, correlation_id, request_hash) VALUES (?, ?, ?, ?, ?)", journalId, transferId, request.idempotencyKey(), request.correlationId(), requestHash);
        jdbc.update("INSERT INTO journal_entry(id, journal_id, account_id, amount_minor, direction, currency) VALUES (?, ?, ?, ?, 'DEBIT', ?), (?, ?, ?, ?, 'CREDIT', ?)", UUID.randomUUID(), journalId, request.sourceAccountId(), request.amountMinor(), request.currency(), UUID.randomUUID(), journalId, request.destinationAccountId(), request.amountMinor(), request.currency());
        OutboxEvent event = new OutboxEvent(UUID.randomUUID(), "TRANSFER", transferId, "TRANSFER_REQUESTED", "1.0", 1, request.occurredAt(), request.correlationId(), request.causationId(), request.idempotencyKey(), request.traceId(), new OutboxEvent.Payload(transferId, request.sourceParticipantId(), request.destinationParticipantId(), request.amountMinor(), request.currency(), "INTER_NETWORK", request.sourceNetworkId(), request.destinationNetworkId()), "");
        try {
            Timestamp occurredAt = Timestamp.from(event.occurredAt());
            jdbc.update("INSERT INTO inter_network_outbox(event_id, aggregate_type, aggregate_id, event_name, schema_version, event_version, occurred_at, correlation_id, causation_id, idempotency_key, trace_id, payload, serialized_envelope, payload_hash) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?)", event.eventId(), event.aggregateType(), event.aggregateId(), event.eventName(), event.schemaVersion(), event.version(), occurredAt, event.correlationId(), event.causationId(), event.idempotencyKey(), event.traceId(), event.canonicalJson(), event.canonicalJson(), event.payloadHash());
        } catch (RuntimeException failure) { throw failure; }
        return new InterNetworkTransferService.OrderResult(transferId, event.eventId(), event.payloadHash(), "PENDING");
    }

    private OutboxEvent readOutbox(UUID transferId) {
        return jdbc.queryForObject("SELECT event_id, aggregate_type, aggregate_id, event_name, schema_version, event_version, occurred_at, correlation_id, causation_id, idempotency_key, trace_id, payload_hash, COALESCE(payload #>> '{payload,source_participant_id}', payload->>'source_participant_id'), COALESCE(payload #>> '{payload,destination_participant_id}', payload->>'destination_participant_id'), (COALESCE(payload #>> '{payload,amount_minor}', payload->>'amount_minor'))::bigint, COALESCE(payload #>> '{payload,currency}', payload->>'currency'), COALESCE(payload #>> '{payload,route_kind}', payload->>'route_kind'), COALESCE(payload #>> '{payload,source_network_id}', payload->>'source_network_id'), COALESCE(payload #>> '{payload,destination_network_id}', payload->>'destination_network_id') FROM inter_network_outbox WHERE aggregate_id = ?", (rs, row) -> new OutboxEvent(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), rs.getInt(6), rs.getTimestamp(7).toInstant(), rs.getObject(8, UUID.class), rs.getObject(9, UUID.class), rs.getString(10), rs.getString(11), new OutboxEvent.Payload(transferId, UUID.fromString(rs.getString(13)), UUID.fromString(rs.getString(14)), rs.getLong(15), rs.getString(16), rs.getString(17), UUID.fromString(rs.getString(18)), UUID.fromString(rs.getString(19))), rs.getString(12)), transferId);
    }

    private Balance balance(UUID id) {
        return jdbc.query("SELECT posted_balance_minor, reserved_balance_minor FROM ledger_account WHERE id = ?",
                rs -> rs.next() ? new Balance(rs.getLong(1), rs.getLong(2)) : null, id);
    }

    private Journal readJournal(UUID transactionId) {
        JournalHeader header = jdbc.queryForObject("SELECT id, idempotency_key, correlation_id FROM journal WHERE transaction_id = ?",
                (rs, row) -> new JournalHeader(rs.getObject("id", UUID.class), rs.getString("idempotency_key"), rs.getObject("correlation_id", UUID.class)), transactionId);
        List<LedgerEntry> entries = jdbc.query("SELECT account_id, amount_minor, direction, currency FROM journal_entry WHERE journal_id = ? ORDER BY id",
                (rs, row) -> new LedgerEntry(rs.getObject("account_id", UUID.class), rs.getLong("amount_minor"),
                        LedgerEntry.Direction.valueOf(rs.getString("direction")), rs.getString("currency")), header.id());
        return new Journal(header.id(), transactionId, header.idempotencyKey(), header.correlationId(), entries, Instant.now());
    }

    private static String hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private record ExistingJournal(UUID transactionId, String requestHash) {}
    private record QrAccount(UUID id, String participantId, UUID customerId, String currency) {}
    private record ExistingReservation(UUID id, UUID accountId, long amountMinor, String requestHash) {}
    private record JournalHeader(UUID id, String idempotencyKey, UUID correlationId) {}
    private record Balance(long postedMinor, long reservedMinor) {}
}
