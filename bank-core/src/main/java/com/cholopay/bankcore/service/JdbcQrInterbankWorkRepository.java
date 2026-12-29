package com.cholopay.bankcore.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Durable payer-bank work identity and lease state for one remote QR payment. */
@Repository
public class JdbcQrInterbankWorkRepository {
    private final JdbcTemplate jdbc;
    public JdbcQrInterbankWorkRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional
    public Work enqueue(WorkRequest request) {
        validate(request);
        UUID eventId = UUID.nameUUIDFromBytes(("qr-interbank-event:" + request.transferId()).getBytes(StandardCharsets.UTF_8));
        jdbc.update("INSERT INTO qr_interbank_work(transfer_id,event_id,idempotency_key,source_participant_id,source_account_id," +
                        "destination_participant_id,destination_account_id,amount_minor,currency,protocol_version,payment_fingerprint,correlation_id,reference," +
                        "qr_kind,qr_payload_hash,qr_key_id,qr_payload_id,qr_expires_at,qr_reference) " +
                        "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT (transfer_id) DO NOTHING",
                request.transferId(), eventId, request.idempotencyKey(), request.sourceParticipantId(), request.sourceAccountId(),
                request.destinationParticipantId(), request.destinationAccountId(), request.amountMinor(), request.currency(),
                request.protocolVersion(), request.paymentFingerprint(), request.correlationId(), request.reference(),
                request.qrKind(), request.qrPayloadHash(), request.qrKeyId(), request.qrPayloadId(), request.qrExpiresAt() == null ? null : java.sql.Timestamp.from(request.qrExpiresAt()), request.qrReference());
        Work existing = findForUpdate(request.transferId());
        if (existing == null) throw new IllegalStateException("durable QR work was not stored");
        if (!sameIdentity(existing, request)) throw new JdbcQrReservationService.IdempotencyConflictException();
        return existing;
    }

    @Transactional
    public List<LeasedWork> claimDue(Instant now, int limit, Duration leaseDuration) {
        int bounded = Math.max(1, Math.min(limit, 100));
        UUID token = UUID.randomUUID();
        Instant until = now.plus(leaseDuration);
        return jdbc.query("WITH picked AS (SELECT transfer_id FROM qr_interbank_work WHERE status='PENDING' AND next_attempt_at<=? " +
                        "AND (lease_until IS NULL OR lease_until<?) ORDER BY next_attempt_at,created_at FOR UPDATE SKIP LOCKED LIMIT ?) " +
                        "UPDATE qr_interbank_work w SET lease_token=?,lease_until=?,attempt_count=attempt_count+1,updated_at=CURRENT_TIMESTAMP " +
                        "FROM picked WHERE w.transfer_id=picked.transfer_id RETURNING w.transfer_id,w.event_id,w.idempotency_key,w.source_participant_id,w.source_account_id," +
                        "w.destination_participant_id,w.destination_account_id,w.amount_minor,w.currency,w.protocol_version,w.payment_fingerprint,w.correlation_id,w.reference,w.status,w.attempt_count,w.last_error,w.bank_journal_id,w.qr_kind,w.qr_payload_hash,w.qr_key_id,w.qr_payload_id,w.qr_expires_at,w.qr_reference,w.lease_token",
                (rs, row) -> new LeasedWork(readWork(rs), rs.getObject(24, UUID.class)), java.sql.Timestamp.from(now), java.sql.Timestamp.from(now), bounded, token, java.sql.Timestamp.from(until));
    }

    @Transactional
    public void retry(LeasedWork work, String error, boolean reconciliationRequired) {
        jdbc.update("UPDATE qr_interbank_work SET status=?,last_error=?,next_attempt_at=CURRENT_TIMESTAMP + (? || ' seconds')::interval,lease_token=NULL,lease_until=NULL,updated_at=CURRENT_TIMESTAMP WHERE transfer_id=? AND lease_token=? AND status='PENDING'",
                reconciliationRequired ? "RECONCILIATION_REQUIRED" : "PENDING", trim(error), backoff(work.attemptCount()), work.transferId(), work.leaseToken());
    }

    @Transactional
    public void complete(LeasedWork work, String status, UUID operationId, UUID journalId, String centralStatus,
                         UUID evidenceReference, UUID centralJournalId, String evidenceHash) {
        jdbc.update("UPDATE qr_interbank_work SET status=?,bank_operation_id=?,bank_journal_id=?,central_status=?,evidence_reference=?,central_journal_id=?,evidence_hash=?,last_error=NULL,lease_token=NULL,lease_until=NULL,updated_at=CURRENT_TIMESTAMP WHERE transfer_id=? AND lease_token=? AND status='PENDING'",
                status, operationId, journalId, centralStatus, evidenceReference, centralJournalId, evidenceHash, work.transferId(), work.leaseToken());
    }

    @Transactional(readOnly = true)
    public Work find(UUID transferId) { return findForUpdate(transferId); }

    private Work findForUpdate(UUID transferId) {
        List<Work> rows = jdbc.query("SELECT transfer_id,event_id,idempotency_key,source_participant_id,source_account_id,destination_participant_id,destination_account_id,amount_minor,currency,protocol_version,payment_fingerprint,correlation_id,reference,status,attempt_count,last_error,bank_journal_id,qr_kind,qr_payload_hash,qr_key_id,qr_payload_id,qr_expires_at,qr_reference FROM qr_interbank_work WHERE transfer_id=?" , (rs,row) -> readWork(rs), transferId);
        return rows.isEmpty() ? null : rows.get(0);
    }
    private static Work readWork(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Work(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),rs.getString(3),rs.getObject(4,UUID.class),rs.getObject(5,UUID.class),rs.getObject(6,UUID.class),rs.getObject(7,UUID.class),rs.getLong(8),rs.getString(9),rs.getString(10),rs.getString(11),rs.getObject(12,UUID.class),rs.getString(13),rs.getString(14),rs.getInt(15),rs.getString(16),rs.getObject(17,UUID.class),rs.getString(18),rs.getString(19),rs.getObject(20,UUID.class),rs.getObject(21,UUID.class),rs.getTimestamp(22)==null?null:rs.getTimestamp(22).toInstant(),rs.getString(23));
    }
    private static boolean sameIdentity(Work w, WorkRequest r) {
        return w.eventId().equals(UUID.nameUUIDFromBytes(("qr-interbank-event:"+r.transferId()).getBytes(StandardCharsets.UTF_8))) && w.idempotencyKey().equals(r.idempotencyKey()) && w.sourceParticipantId().equals(r.sourceParticipantId()) && w.sourceAccountId().equals(r.sourceAccountId()) && w.destinationParticipantId().equals(r.destinationParticipantId()) && w.destinationAccountId().equals(r.destinationAccountId()) && w.amountMinor()==r.amountMinor() && w.currency().equals(r.currency()) && w.protocolVersion().equals(r.protocolVersion()) && w.paymentFingerprint().equals(r.paymentFingerprint()) && w.correlationId().equals(r.correlationId()) && java.util.Objects.equals(w.reference(),r.reference()) && java.util.Objects.equals(w.qrKind(),r.qrKind()) && java.util.Objects.equals(w.qrPayloadHash(),r.qrPayloadHash()) && java.util.Objects.equals(w.qrKeyId(),r.qrKeyId()) && java.util.Objects.equals(w.qrPayloadId(),r.qrPayloadId()) && sameInstant(w.qrExpiresAt(),r.qrExpiresAt()) && java.util.Objects.equals(w.qrReference(),r.qrReference());
    }
    private static boolean sameInstant(java.time.Instant stored, java.time.Instant requested) {
        if (stored == null || requested == null) return stored == requested;
        return stored.equals(databaseRounded(requested));
    }
    private static java.time.Instant databaseRounded(java.time.Instant value) {
        long micros = (value.getNano() + 500L) / 1_000L;
        if (micros == 1_000_000L) return Instant.ofEpochSecond(value.getEpochSecond() + 1);
        return Instant.ofEpochSecond(value.getEpochSecond(), micros * 1_000L);
    }
    private static String trim(String s) { return s == null ? "" : s.substring(0, Math.min(240, s.length())); }
    private static int backoff(int attempt) { return Math.min(300, 1 << Math.min(8, Math.max(0, attempt-1))); }
    private void validate(WorkRequest r) { if (r==null||r.transferId()==null||r.sourceParticipantId()==null||r.sourceAccountId()==null||r.destinationParticipantId()==null||r.destinationAccountId()==null||r.correlationId()==null||r.amountMinor()<=0||!"USD".equals(r.currency())||!JdbcQrReservationService.PROTOCOL_VERSION.equals(r.protocolVersion())||r.idempotencyKey()==null||r.idempotencyKey().isBlank()||r.idempotencyKey().length()>160||r.paymentFingerprint()==null||!r.paymentFingerprint().matches("[0-9a-f]{64}")||r.qrKind()==null||r.qrPayloadHash()==null||!r.qrPayloadHash().matches("[0-9a-f]{64}")||r.qrKeyId()==null||("DYNAMIC".equals(r.qrKind())&&(r.qrPayloadId()==null||r.qrExpiresAt()==null||r.qrReference()==null||r.qrReference().isBlank()))) throw new IllegalArgumentException("remote QR work identity is invalid"); }

    public record WorkRequest(UUID transferId,String idempotencyKey,UUID sourceParticipantId,UUID sourceAccountId,UUID destinationParticipantId,UUID destinationAccountId,long amountMinor,String currency,String protocolVersion,String paymentFingerprint,UUID correlationId,String reference,String qrKind,String qrPayloadHash,UUID qrKeyId,UUID qrPayloadId,java.time.Instant qrExpiresAt,String qrReference) {}
    public record Work(UUID transferId,UUID eventId,String idempotencyKey,UUID sourceParticipantId,UUID sourceAccountId,UUID destinationParticipantId,UUID destinationAccountId,long amountMinor,String currency,String protocolVersion,String paymentFingerprint,UUID correlationId,String reference,String status,int attemptCount,String lastError,UUID bankJournalId,String qrKind,String qrPayloadHash,UUID qrKeyId,UUID qrPayloadId,java.time.Instant qrExpiresAt,String qrReference) {}
    public record LeasedWork(UUID transferId,UUID eventId,String idempotencyKey,UUID sourceParticipantId,UUID sourceAccountId,UUID destinationParticipantId,UUID destinationAccountId,long amountMinor,String currency,String protocolVersion,String paymentFingerprint,UUID correlationId,String reference,String status,int attemptCount,String lastError,UUID bankJournalId,String qrKind,String qrPayloadHash,UUID qrKeyId,UUID qrPayloadId,java.time.Instant qrExpiresAt,String qrReference,UUID leaseToken) { LeasedWork(Work w,UUID t){this(w.transferId(),w.eventId(),w.idempotencyKey(),w.sourceParticipantId(),w.sourceAccountId(),w.destinationParticipantId(),w.destinationAccountId(),w.amountMinor(),w.currency(),w.protocolVersion(),w.paymentFingerprint(),w.correlationId(),w.reference(),w.status(),w.attemptCount(),w.lastError(),w.bankJournalId(),w.qrKind(),w.qrPayloadHash(),w.qrKeyId(),w.qrPayloadId(),w.qrExpiresAt(),w.qrReference(),t);} }
}
