package com.cholopay.bankcore;

import com.cholopay.bankcore.service.JdbcPublicAccountService;
import com.cholopay.bankcore.service.JdbcQrReservationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("integration")
@SpringBootTest
@TestPropertySource(properties = {"cholopay.participant-id=BANCO_COSTA", "BANK_QR_INTERBANK_CLEARING_ACCOUNT_ID=00000000-0000-4000-8000-000000000999"})
class JdbcQrReservationServiceIntegrationTest {
    private static final UUID SOURCE_PARTICIPANT = UUID.fromString("00000000-0000-4000-8000-000000000101");
    private static final String PARTICIPANT = "BANCO_COSTA";
    private static final UUID CLEARING_ACCOUNT = UUID.fromString("00000000-0000-4000-8000-000000000999");

    @Autowired JdbcTemplate jdbc;
    @Autowired JdbcQrReservationService reservations;

    private UUID customerId;
    private UUID sourceAccountId;
    private String customerToken;
    private final List<UUID> createdTransfers = new ArrayList<>();

    @BeforeEach
    void createCustomerAccount() {
        jdbc.update("INSERT INTO ledger_account(id, owner_ref, currency, posted_balance_minor, reserved_balance_minor, participant_id) VALUES (?, 'clearing:qr-test', 'USD', 0, 0, ?) ON CONFLICT (id) DO UPDATE SET posted_balance_minor=0,reserved_balance_minor=0", CLEARING_ACCOUNT, PARTICIPANT);
        customerId = UUID.randomUUID();
        sourceAccountId = UUID.randomUUID();
        customerToken = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO public_customer(id, participant_id, synthetic_reference, api_token_hash) VALUES (?, ?, ?, ?)",
                customerId, PARTICIPANT, "qr-service-" + UUID.randomUUID(), JdbcPublicAccountService.hashToken(customerToken));
        jdbc.update("INSERT INTO ledger_account(id, owner_ref, currency, posted_balance_minor, reserved_balance_minor, participant_id, customer_id) "
                        + "VALUES (?, ?, 'USD', 500, 0, ?, ?)",
                sourceAccountId, "customer:" + customerId, PARTICIPANT, customerId);
    }

    @AfterEach
    void removeCustomerAccount() {
        for (UUID transferId : createdTransfers) {
            jdbc.update("DELETE FROM qr_reservation_operation WHERE transfer_id = ?", transferId);
            jdbc.update("DELETE FROM journal_entry WHERE journal_id IN (SELECT id FROM journal WHERE transaction_id = ?)", transferId);
            jdbc.update("DELETE FROM journal WHERE transaction_id = ?", transferId);
            jdbc.update("DELETE FROM balance_reservation WHERE transfer_id = ?", transferId);
        }
        jdbc.update("DELETE FROM qr_reservation_operation WHERE customer_id = ?", customerId);
        jdbc.update("DELETE FROM balance_reservation WHERE account_id = ?", sourceAccountId);
        jdbc.update("DELETE FROM ledger_account WHERE id = ?", sourceAccountId);
        jdbc.update("DELETE FROM public_customer WHERE id = ?", customerId);
        jdbc.update("DELETE FROM ledger_account WHERE id = ?", CLEARING_ACCOUNT);
        createdTransfers.clear();
    }

    @Test
    void reservesAndReplaysWithoutDebitingOrCreatingJournalOrOutbox() {
        UUID transferId = UUID.randomUUID();
        String fingerprint = "a".repeat(64);

        JdbcQrReservationService.ReservationResult first = reserve(transferId, 125, fingerprint, "qr-service-replay");
        JdbcQrReservationService.ReservationResult replay = reserve(transferId, 125, fingerprint, "qr-service-replay");

        assertEquals("ACTIVE", first.status());
        assertFalse(first.replayed());
        assertTrue(replay.replayed());
        assertEquals(first.reservationId(), replay.reservationId());
        assertEquals(500, postedBalance());
        assertEquals(375, availableBalance());
        assertEquals(1, reservationCount(transferId));
        assertEquals(1, operationCount(transferId));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE transaction_id = ?", Integer.class, transferId));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM inter_network_outbox WHERE aggregate_id = ?", Integer.class, transferId));
    }

    @Test
    void rejectsUnownedAccountAndInsufficientFundsWithoutCreatingAnyOperation() {
        UUID transferId = UUID.randomUUID();
        UUID insufficientTransferId = UUID.randomUUID();
        assertThrows(JdbcPublicAccountService.AccountNotAccessibleException.class,
                () -> reservations.reserve(PARTICIPANT, SOURCE_PARTICIPANT, UUID.randomUUID().toString(),
                        transferId, sourceAccountId, 100, "USD", JdbcQrReservationService.PROTOCOL_VERSION,
                        "b".repeat(64), "qr-service-owner"));
        assertThrows(JdbcQrReservationService.InsufficientFundsException.class,
                () -> reserve(insufficientTransferId, 501, "c".repeat(64), "qr-service-funds"));
        assertEquals(500, postedBalance());
        assertEquals(500, availableBalance());
        assertEquals(0, reservationCount(transferId));
        assertEquals(0, operationCount(transferId));
        assertEquals(0, reservationCount(insufficientTransferId));
        assertEquals(0, operationCount(insufficientTransferId));
    }

    @Test
    void conflictingReplayDoesNotChangeTheDurableReservation() {
        UUID transferId = UUID.randomUUID();
        JdbcQrReservationService.ReservationResult original = reserve(transferId, 125, "d".repeat(64), "qr-service-conflict");

        assertThrows(JdbcQrReservationService.IdempotencyConflictException.class,
                () -> reserve(transferId, 126, "d".repeat(64), "qr-service-conflict"));

        assertEquals(500, postedBalance());
        assertEquals(375, availableBalance());
        assertEquals(1, reservationCount(transferId));
        assertEquals(1, operationCount(transferId));
        assertEquals(original.reservationId(), jdbc.queryForObject("SELECT id FROM balance_reservation WHERE transfer_id = ?", UUID.class, transferId));
        assertEquals(125, jdbc.queryForObject("SELECT amount_minor FROM balance_reservation WHERE transfer_id = ?", Long.class, transferId));
    }

    @Test
    void concurrentIdenticalRequestsCreateExactlyOneReservation() throws Exception {
        UUID transferId = UUID.randomUUID();
        String fingerprint = "e".repeat(64);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<JdbcQrReservationService.ReservationResult> first = executor.submit(() -> concurrentReserve(ready, start, transferId, fingerprint));
            Future<JdbcQrReservationService.ReservationResult> second = executor.submit(() -> concurrentReserve(ready, start, transferId, fingerprint));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            JdbcQrReservationService.ReservationResult firstResult = first.get(10, TimeUnit.SECONDS);
            JdbcQrReservationService.ReservationResult secondResult = second.get(10, TimeUnit.SECONDS);

            assertEquals(firstResult.reservationId(), secondResult.reservationId());
            assertNotEquals(firstResult.replayed(), secondResult.replayed());
            assertEquals(500, postedBalance());
            assertEquals(375, availableBalance());
            assertEquals(1, reservationCount(transferId));
            assertEquals(1, operationCount(transferId));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE transaction_id = ?", Integer.class, transferId));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM inter_network_outbox WHERE aggregate_id = ?", Integer.class, transferId));
        } finally {
            executor.shutdownNow();
        }
    }

    private JdbcQrReservationService.ReservationResult concurrentReserve(CountDownLatch ready, CountDownLatch start,
                                                                          UUID transferId, String fingerprint) throws InterruptedException {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("concurrent reservation test did not start");
        return reserve(transferId, 125, fingerprint, "qr-service-concurrent");
    }

    @Test
    void capturesExactlyOnceOnlyWithSettlementEvidenceAndReturnsBankJournalOnReplay() {
        UUID transferId = UUID.randomUUID();
        String fingerprint = "f".repeat(64);
        reserve(transferId, 125, fingerprint, "qr-capture-operation");
        UUID centralJournalId = UUID.randomUUID();
        String evidenceHash = "a".repeat(64);

        JdbcQrReservationService.LifecycleResult first = reservations.capture(PARTICIPANT, SOURCE_PARTICIPANT,
                transferId, sourceAccountId, 125, "USD", JdbcQrReservationService.PROTOCOL_VERSION,
                fingerprint, "capture-key", "SETTLED_JOURNAL_COMMITTED", centralJournalId, centralJournalId, evidenceHash);
        JdbcQrReservationService.LifecycleResult replay = reservations.capture(PARTICIPANT, SOURCE_PARTICIPANT,
                transferId, sourceAccountId, 125, "USD", JdbcQrReservationService.PROTOCOL_VERSION,
                fingerprint, "capture-key", "SETTLED_JOURNAL_COMMITTED", centralJournalId, centralJournalId, evidenceHash);

        assertFalse(first.replayed());
        assertTrue(replay.replayed());
        assertEquals(first.reservationId(), replay.reservationId());
        assertEquals(first.journalId(), replay.journalId());
        assertNotEquals(centralJournalId, first.journalId());
        assertEquals(375, postedBalance());
        assertEquals(375, availableBalance());
        assertEquals(125, jdbc.queryForObject("SELECT posted_balance_minor FROM ledger_account WHERE id = ?", Long.class, CLEARING_ACCOUNT));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE transaction_id = ?", Integer.class, transferId));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM journal_entry WHERE journal_id = ?", Integer.class, first.journalId()));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id = ? AND operation_type = 'CAPTURE'", Integer.class, transferId));
    }

    @Test
    void workerRecoveryReplaysConfirmedOperationWithDifferentKeyOnlyForExactEvidenceIdentity() {
        UUID transferId = UUID.randomUUID();
        String fingerprint = "f".repeat(64);
        reserve(transferId, 125, fingerprint, "public-qr:durable-key");
        UUID centralJournalId = UUID.randomUUID();
        String evidenceHash = "c".repeat(64);

        JdbcQrReservationService.LifecycleResult first = reservations.capture(PARTICIPANT, SOURCE_PARTICIPANT,
                transferId, sourceAccountId, 125, "USD", JdbcQrReservationService.PROTOCOL_VERSION,
                fingerprint, "http-raw-key", "SETTLED_JOURNAL_COMMITTED", centralJournalId, centralJournalId, evidenceHash);
        JdbcQrReservationService.LifecycleResult replay = reservations.captureWorkerRecovery(PARTICIPANT, SOURCE_PARTICIPANT,
                transferId, sourceAccountId, 125, "USD", JdbcQrReservationService.PROTOCOL_VERSION,
                fingerprint, "worker-recovery-key", "SETTLED_JOURNAL_COMMITTED", centralJournalId, centralJournalId, evidenceHash);

        assertFalse(first.replayed());
        assertTrue(replay.replayed());
        assertEquals(first.operationId(), replay.operationId());
        assertEquals(first.reservationId(), replay.reservationId());
        assertEquals(first.journalId(), replay.journalId());
        assertEquals(375, postedBalance());
        assertEquals(375, availableBalance());

        assertThrows(JdbcQrReservationService.IdempotencyConflictException.class,
                () -> reservations.capture(PARTICIPANT, SOURCE_PARTICIPANT,
                        transferId, sourceAccountId, 125, "USD", JdbcQrReservationService.PROTOCOL_VERSION,
                        fingerprint, "different-http-key", "SETTLED_JOURNAL_COMMITTED", centralJournalId, centralJournalId, evidenceHash));
        assertThrows(JdbcQrReservationService.IdempotencyConflictException.class,
                () -> reservations.captureWorkerRecovery(PARTICIPANT, SOURCE_PARTICIPANT,
                        transferId, sourceAccountId, 125, "USD", JdbcQrReservationService.PROTOCOL_VERSION,
                        fingerprint, "changed-evidence-key", "SETTLED_JOURNAL_COMMITTED", centralJournalId, centralJournalId, "d".repeat(64)));
        assertEquals(375, postedBalance());
        assertEquals(375, availableBalance());
    }

    @Test
    void workerRecoveryReplaysReleaseWithDifferentKeyOnlyForExactEvidenceIdentity() {
        UUID transferId = UUID.randomUUID();
        String fingerprint = "9".repeat(64);
        reserve(transferId, 125, fingerprint, "public-qr:release-key");
        UUID terminalDecisionId = UUID.randomUUID();
        String evidenceHash = "b".repeat(64);

        JdbcQrReservationService.LifecycleResult first = reservations.release(PARTICIPANT, SOURCE_PARTICIPANT,
                transferId, sourceAccountId, 125, "USD", JdbcQrReservationService.PROTOCOL_VERSION,
                fingerprint, "http-release-key", "REJECTED_TERMINAL_EVIDENCE", terminalDecisionId, null, evidenceHash);
        JdbcQrReservationService.LifecycleResult replay = reservations.releaseWorkerRecovery(PARTICIPANT, SOURCE_PARTICIPANT,
                transferId, sourceAccountId, 125, "USD", JdbcQrReservationService.PROTOCOL_VERSION,
                fingerprint, "worker-release-key", "REJECTED_TERMINAL_EVIDENCE", terminalDecisionId, null, evidenceHash);

        assertFalse(first.replayed());
        assertTrue(replay.replayed());
        assertEquals(first.operationId(), replay.operationId());
        assertEquals(first.reservationId(), replay.reservationId());
        assertEquals(500, postedBalance());
        assertEquals(500, availableBalance());

        assertThrows(JdbcQrReservationService.IdempotencyConflictException.class,
                () -> reservations.release(PARTICIPANT, SOURCE_PARTICIPANT,
                        transferId, sourceAccountId, 125, "USD", JdbcQrReservationService.PROTOCOL_VERSION,
                        fingerprint, "different-http-release-key", "REJECTED_TERMINAL_EVIDENCE", terminalDecisionId, null, evidenceHash));
        assertThrows(JdbcQrReservationService.IdempotencyConflictException.class,
                () -> reservations.releaseWorkerRecovery(PARTICIPANT, SOURCE_PARTICIPANT,
                        transferId, sourceAccountId, 125, "USD", JdbcQrReservationService.PROTOCOL_VERSION,
                        fingerprint, "changed-decision-key", "REJECTED_TERMINAL_EVIDENCE", UUID.randomUUID(), null, evidenceHash));
        assertEquals(500, postedBalance());
        assertEquals(500, availableBalance());
    }

    @Test
    void releaseRequiresPersistedTerminalEvidenceAndCannotReleaseCapturedFunds() {
        UUID transferId = UUID.randomUUID();
        String fingerprint = "9".repeat(64);
        reserve(transferId, 125, fingerprint, "qr-release-operation");
        UUID terminalDecisionId = UUID.randomUUID();
        String evidenceHash = "b".repeat(64);

        JdbcQrReservationService.LifecycleResult first = reservations.release(PARTICIPANT, SOURCE_PARTICIPANT,
                transferId, sourceAccountId, 125, "USD", JdbcQrReservationService.PROTOCOL_VERSION,
                fingerprint, "release-key", "REJECTED_TERMINAL_EVIDENCE", terminalDecisionId, null, evidenceHash);
        JdbcQrReservationService.LifecycleResult replay = reservations.release(PARTICIPANT, SOURCE_PARTICIPANT,
                transferId, sourceAccountId, 125, "USD", JdbcQrReservationService.PROTOCOL_VERSION,
                fingerprint, "release-key", "REJECTED_TERMINAL_EVIDENCE", terminalDecisionId, null, evidenceHash);

        assertFalse(first.replayed());
        assertTrue(replay.replayed());
        assertEquals(first.reservationId(), replay.reservationId());
        assertEquals(500, postedBalance());
        assertEquals(500, availableBalance());
        assertEquals(0, jdbc.queryForObject("SELECT posted_balance_minor FROM ledger_account WHERE id = ?", Long.class, CLEARING_ACCOUNT));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE transaction_id = ?", Integer.class, transferId));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id = ? AND operation_type = 'RELEASE'", Integer.class, transferId));
    }

    private JdbcQrReservationService.ReservationResult reserve(UUID transferId, long amountMinor,
                                                                 String fingerprint, String idempotencyKey) {
        createdTransfers.add(transferId);
        return reservations.reserve(PARTICIPANT, SOURCE_PARTICIPANT, customerToken, transferId, sourceAccountId,
                amountMinor, "USD", JdbcQrReservationService.PROTOCOL_VERSION, fingerprint, idempotencyKey);
    }

    private long postedBalance() {
        return jdbc.queryForObject("SELECT posted_balance_minor FROM ledger_account WHERE id = ?", Long.class, sourceAccountId);
    }

    private long availableBalance() {
        return jdbc.queryForObject("SELECT posted_balance_minor - reserved_balance_minor FROM ledger_account WHERE id = ?", Long.class, sourceAccountId);
    }

    private int reservationCount(UUID transferId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM balance_reservation WHERE transfer_id = ?", Integer.class, transferId);
    }

    private int operationCount(UUID transferId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id = ?", Integer.class, transferId);
    }
}
