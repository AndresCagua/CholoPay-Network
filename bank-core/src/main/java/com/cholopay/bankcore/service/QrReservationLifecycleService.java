package com.cholopay.bankcore.service;

import org.springframework.stereotype.Service;

import java.util.UUID;

/** Authenticated bank-owned terminal lifecycle facade; it never infers a terminal decision. */
@Service
public class QrReservationLifecycleService {
    private final JdbcQrReservationService reservations;

    public QrReservationLifecycleService(JdbcQrReservationService reservations) {
        this.reservations = reservations;
    }

    public JdbcQrReservationService.LifecycleResult capture(String participantId, UUID sourceParticipantId,
            UUID transferId, UUID sourceAccountId, long amountMinor, String currency, String protocolVersion,
            String paymentFingerprint, String idempotencyKey, String centralStatus, UUID evidenceReference,
            UUID centralJournalId, String evidenceHash) {
        return reservations.capture(participantId, sourceParticipantId, transferId, sourceAccountId, amountMinor,
                currency, protocolVersion, paymentFingerprint, idempotencyKey, centralStatus, evidenceReference,
                centralJournalId, evidenceHash);
    }

    public JdbcQrReservationService.LifecycleResult release(String participantId, UUID sourceParticipantId,
            UUID transferId, UUID sourceAccountId, long amountMinor, String currency, String protocolVersion,
            String paymentFingerprint, String idempotencyKey, String centralStatus, UUID evidenceReference,
            UUID centralJournalId, String evidenceHash) {
        return reservations.release(participantId, sourceParticipantId, transferId, sourceAccountId, amountMinor,
                currency, protocolVersion, paymentFingerprint, idempotencyKey, centralStatus, evidenceReference,
                centralJournalId, evidenceHash);
    }
}
