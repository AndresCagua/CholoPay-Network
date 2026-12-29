package com.cholopay.bankcore;

import com.cholopay.bankcore.service.JdbcQrInterbankWorkRepository;
import com.cholopay.bankcore.service.QrInterbankNetworkClient;
import com.cholopay.bankcore.service.QrInterbankRecoveryService;
import com.cholopay.bankcore.service.QrOwnerClaimClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.mockito.InOrder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Tag("integration")
@SpringBootTest
@TestPropertySource(properties = {
        "cholopay.participant-id=BANCO_COSTA",
        "cholopay.qr-reservations-enabled=true",
        "cholopay.qr-reservations.interbank-clearing-account-id=00000000-0000-4000-8000-000000000004",
        "cholopay.qr-network.base-url=http://network.test",
        "cholopay.qr-network.participant-token=test-token",
        "cholopay.qr-recovery.poll-delay-ms=3600000"
})
class QrInterbankRecoveryIntegrationTest {
    private static final UUID SOURCE_PARTICIPANT = UUID.fromString("00000000-0000-4000-8000-000000000101");
    private static final UUID DESTINATION_PARTICIPANT = UUID.fromString("00000000-0000-4000-8000-000000000102");
    private static final UUID RECEIVER_CLEARING = UUID.fromString("00000000-0000-4000-8000-000000000104");
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired QrInterbankRecoveryService recovery;
    @MockBean QrInterbankNetworkClient network;
    @MockBean QrOwnerClaimClient owner;
    private final List<UUID> transfers = new ArrayList<>();
    private final List<UUID> customers = new ArrayList<>();
    private final List<UUID> accounts = new ArrayList<>();

    @AfterEach void cleanup() {
        for (UUID transfer : transfers) {
            jdbc.update("DELETE FROM qr_interbank_work WHERE transfer_id=?", transfer);
            jdbc.update("DELETE FROM qr_reservation_operation WHERE transfer_id=?", transfer);
            jdbc.update("DELETE FROM journal_entry WHERE journal_id IN (SELECT id FROM journal WHERE transaction_id=?)", transfer);
            jdbc.update("DELETE FROM journal WHERE transaction_id=?", transfer);
            jdbc.update("DELETE FROM balance_reservation WHERE transfer_id=?", transfer);
        }
        for (UUID account : accounts) jdbc.update("DELETE FROM ledger_account WHERE id=?", account);
        for (UUID customer : customers) jdbc.update("DELETE FROM public_customer WHERE id=?", customer);
    }

    @Test void exactSettledEvidenceCapturesReservationAndWritesCaptureJournal() throws Exception {
        Fixture f = fixture();
        JsonNode evidence = evidence(f, "SETTLED_JOURNAL_COMMITTED", UUID.randomUUID(), null);
        when(network.evidence(any())).thenReturn(evidence);
        doNothing().when(network).claim(any()); doNothing().when(network).link(any());
        doNothing().when(network).validating(any()); doNothing().when(network).fundsReserved(any());
        doNothing().when(network).ready(any());
        doNothing().when(network).captureEvidence(any(), any(), any(), any(), any());
        recovery.recoverOnce();
        assertEquals("CAPTURED", status(f.transfer));
        assertEquals(0L, balance(f.source, "reserved_balance_minor"));
        assertEquals(750L, balance(f.source, "posted_balance_minor"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE transaction_id=?", Integer.class, f.transfer));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id=? AND operation_type='CAPTURE'", Integer.class, f.transfer));
        InOrder order = inOrder(network);
        order.verify(network).claim(any());
        order.verify(network).link(any());
        order.verify(network).validating(any());
        order.verify(network).fundsReserved(any());
        order.verify(network).ready(any());
        order.verify(network).evidence(any());
        order.verify(network).captureEvidence(any(), any(), any(), any(), any());
    }

    @Test void settledEvidenceAcceptsEquivalentQrExpiryFormats() throws Exception {
        Instant expiry = Instant.parse("2035-01-01T00:00:00.123450Z");
        String networkExpiryText = "2035-01-01T00:00:00.12345Z";
        assertEquals(expiry, Instant.parse(networkExpiryText));
        org.junit.jupiter.api.Assertions.assertNotEquals(expiry.toString(), networkExpiryText);
        Fixture f = dynamicFixture(expiry);
        JsonNode evidence = evidence(f, "SETTLED_JOURNAL_COMMITTED", UUID.randomUUID(), null, networkExpiryText);
        when(network.evidence(any())).thenReturn(evidence);
        doNothing().when(network).claim(any()); doNothing().when(network).link(any());
        doNothing().when(network).validating(any()); doNothing().when(network).fundsReserved(any());
        doNothing().when(network).ready(any()); doNothing().when(network).captureEvidence(any(), any(), any(), any(), any());

        recovery.recoverOnce();

        assertEquals("CAPTURED", status(f.transfer));
        assertEquals(0L, balance(f.source, "reserved_balance_minor"));
        assertEquals(750L, balance(f.source, "posted_balance_minor"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE transaction_id=?", Integer.class, f.transfer));
        verify(network).captureEvidence(any(), any(), any(), any(), any());
    }

    @Test void goJsonEvidenceSerializationMatchesNetworkEscapes() throws Exception {
        ObjectNode evidence = mapper.createObjectNode();
        evidence.put("reference", "AB&A<>" + String.valueOf((char) 0x2028) + String.valueOf((char) 0x2029));
        assertEquals("{\"reference\":\"AB\\u0026A\\u003c\\u003e\\u2028\\u2029\"}",
                new String(productionGoJsonBytes(evidence), StandardCharsets.UTF_8));
    }

    @ParameterizedTest
    @MethodSource("goJsonEscapeCases")
    void settledEvidenceHashMatchesGoEscapesForQrReference(String reference) throws Exception {
        Fixture f = dynamicFixture(Instant.parse("2035-01-01T00:00:00Z"), reference);
        JsonNode evidence = evidence(f, "SETTLED_JOURNAL_COMMITTED", UUID.randomUUID(), null);
        when(network.evidence(any())).thenReturn(evidence);
        doNothing().when(network).claim(any()); doNothing().when(network).link(any());
        doNothing().when(network).validating(any()); doNothing().when(network).fundsReserved(any());
        doNothing().when(network).ready(any()); doNothing().when(network).captureEvidence(any(), any(), any(), any(), any());

        recovery.recoverOnce();

        assertEquals("CAPTURED", status(f.transfer), "last_error=" + lastError(f.transfer));
        assertEquals(0L, balance(f.source, "reserved_balance_minor"));
        assertEquals(750L, balance(f.source, "posted_balance_minor"));
        verify(network).captureEvidence(any(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @MethodSource("goJsonEscapeCases")
    void terminalEvidenceHashMatchesGoEscapesForAuthorizationReference(String authorizationReference) throws Exception {
        Instant expiry = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS).minusSeconds(1);
        Fixture f = dynamicFixture(expiry);
        UUID decision = UUID.randomUUID();
        doAnswer(invocation -> {
            ObjectNode claim = (ObjectNode) ownerClaim(invocation.getArgument(0));
            claim.put("status", "REJECTED_TERMINAL_EVIDENCE");
            claim.put("decisionId", decision.toString());
            claim.put("authorizationReference", authorizationReference);
            return claim;
        }).when(owner).claim(any());
        ObjectNode evidence = (ObjectNode) evidence(f, "REJECTED_TERMINAL_EVIDENCE", null, decision);
        evidence.put("decision_source", "QR_OWNER_EXPIRY");
        evidence.put("authorization_reference", authorizationReference);
        refreshEvidenceHash(evidence);
        when(network.evidence(any())).thenReturn(evidence);
        doNothing().when(network).claim(any()); doNothing().when(network).link(any());
        doNothing().when(network).validating(any());

        recovery.recoverOnce();

        assertEquals("RELEASED", status(f.transfer), "last_error=" + lastError(f.transfer));
        assertEquals(0L, balance(f.source, "reserved_balance_minor"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE transaction_id=?", Integer.class, f.transfer));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id=? AND operation_type='RELEASE'", Integer.class, f.transfer));
    }

    private static Stream<String> goJsonEscapeCases() {
        String lineSeparator = String.valueOf((char) 0x2028);
        String paragraphSeparator = String.valueOf((char) 0x2029);
        return Stream.of("AB", "A&B", "<", ">", "&<>", "A" + lineSeparator, "B" + paragraphSeparator,
                "A&B<>" + lineSeparator + paragraphSeparator);
    }

    @Test void exactPreSettlementTerminalEvidenceReleasesWithoutCentralJournal() throws Exception {
        Fixture f = fixture();
        JsonNode evidence = evidence(f, "REJECTED_TERMINAL_EVIDENCE", null, UUID.randomUUID());
        when(network.evidence(any())).thenReturn(evidence);
        doNothing().when(network).claim(any()); doNothing().when(network).link(any());
        doNothing().when(network).fundsReserved(any()); doNothing().when(network).ready(any());
        recovery.recoverOnce();
        assertEquals("RELEASED", status(f.transfer));
        assertEquals(0L, balance(f.source, "reserved_balance_minor"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE transaction_id=?", Integer.class, f.transfer));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id=? AND operation_type='RELEASE'", Integer.class, f.transfer));
        verify(network, never()).captureEvidence(any(), any(), any(), any(), any());
    }

    @Test void durableOwnerExpiryDecisionReleasesOnlyAfterMatchingNetworkEvidence() throws Exception {
        Instant expiry=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS).minusSeconds(1);
        Fixture f=dynamicFixture(expiry);
        UUID decision=UUID.randomUUID();
        String authorizationReference="qr-owner-expired:"+decision;
        doAnswer(invocation -> {
            ObjectNode claim=(ObjectNode)ownerClaim(invocation.getArgument(0));
            claim.put("status","REJECTED_TERMINAL_EVIDENCE");
            claim.put("decisionId",decision.toString());
            claim.put("authorizationReference",authorizationReference);
            return claim;
        }).when(owner).claim(any());
        ObjectNode evidence=(ObjectNode)evidence(f,"REJECTED_TERMINAL_EVIDENCE",null,decision);
        evidence.put("decision_source","QR_OWNER_EXPIRY");
        evidence.put("authorization_reference",authorizationReference);
        refreshEvidenceHash(evidence);
        when(network.evidence(any())).thenReturn(evidence);
        doNothing().when(network).claim(any()); doNothing().when(network).link(any());
        doNothing().when(network).validating(any());

        recovery.recoverOnce();

        assertEquals("RELEASED",status(f.transfer), "last_error=" + lastError(f.transfer));
        assertEquals(0L,balance(f.source,"reserved_balance_minor"));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE transaction_id=?",Integer.class,f.transfer));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id=? AND operation_type='RELEASE'",Integer.class,f.transfer));
        InOrder order=inOrder(network,owner);
        order.verify(network).claim(any());
        order.verify(network).link(any());
        order.verify(network).validating(any());
        order.verify(owner).claim(any());
        order.verify(network).evidence(any());
        verify(network,never()).fundsReserved(any());
        verify(network,never()).ready(any());
        verify(network,never()).captureEvidence(any(),any(),any(),any(),any());
    }

    @Test void ownerRejectionStatusAloneCannotReleaseWithoutMatchingNetworkEvidence() throws Exception {
        Instant expiry=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS).minusSeconds(1);
        Fixture f=dynamicFixture(expiry);
        UUID decision=UUID.randomUUID();
        String authorizationReference="qr-owner-expired:"+decision;
        doAnswer(invocation -> {
            ObjectNode claim=(ObjectNode)ownerClaim(invocation.getArgument(0));
            claim.put("status","REJECTED_TERMINAL_EVIDENCE");
            claim.put("decisionId",decision.toString());
            claim.put("authorizationReference",authorizationReference);
            return claim;
        }).when(owner).claim(any());
        ObjectNode evidence=(ObjectNode)evidence(f,"REJECTED_TERMINAL_EVIDENCE",null,decision);
        evidence.put("decision_source","NETWORK_ON_REQUEST");
        evidence.put("authorization_reference",authorizationReference);
        refreshEvidenceHash(evidence);
        when(network.evidence(any())).thenReturn(evidence);
        doNothing().when(network).claim(any()); doNothing().when(network).link(any());
        doNothing().when(network).validating(any());

        recovery.recoverOnce();

        assertEquals("RECONCILIATION_REQUIRED",status(f.transfer));
        assertEquals(250L,balance(f.source,"reserved_balance_minor"));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id=? AND operation_type='RELEASE'",Integer.class,f.transfer));
    }

    @Test void ownerClaimTransportFailureCannotReleaseReservation() {
        Fixture f=fixture();
        doNothing().when(network).claim(any()); doNothing().when(network).link(any());
        doNothing().when(network).validating(any());
        doThrow(new RuntimeException("owner connection timed out")).when(owner).claim(any());

        recovery.recoverOnce();

        assertEquals("PENDING",status(f.transfer));
        assertEquals(250L,balance(f.source,"reserved_balance_minor"));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id=? AND operation_type='RELEASE'",Integer.class,f.transfer));
        verify(network,never()).fundsReserved(any());
        verify(network,never()).ready(any());
    }

    @Test void settledEvidenceAfterUncertainReadyStillCaptures() throws Exception {
        Fixture f = fixture();
        JsonNode evidence = evidence(f, "SETTLED_JOURNAL_COMMITTED", UUID.randomUUID(), null);
        when(network.evidence(any())).thenReturn(evidence);
        doNothing().when(network).claim(any()); doNothing().when(network).link(any());
        doNothing().when(network).fundsReserved(any());
        doThrow(new IllegalStateException("ready response was lost after network settlement")).when(network).ready(any());
        doNothing().when(network).captureEvidence(any(), any(), any(), any(), any());
        recovery.recoverOnce();
        assertEquals("CAPTURED", status(f.transfer));
        assertEquals(0L, balance(f.source, "reserved_balance_minor"));
        assertEquals(750L, balance(f.source, "posted_balance_minor"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE transaction_id=?", Integer.class, f.transfer));
        verify(network).captureEvidence(any(), any(), any(), any(), any());
    }

    @Test void terminalEvidenceAfterUncertainFundsReservedReleases() throws Exception {
        Fixture f = fixture();
        JsonNode evidence = evidence(f, "REJECTED_TERMINAL_EVIDENCE", null, UUID.randomUUID());
        when(network.evidence(any())).thenReturn(evidence);
        doNothing().when(network).claim(any()); doNothing().when(network).link(any());
        doThrow(new IllegalStateException("funds-reserved response was lost after terminal decision")).when(network).fundsReserved(any());
        recovery.recoverOnce();
        assertEquals("RELEASED", status(f.transfer));
        assertEquals(0L, balance(f.source, "reserved_balance_minor"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE transaction_id=?", Integer.class, f.transfer));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id=? AND operation_type='RELEASE'", Integer.class, f.transfer));
        verify(network, never()).ready(any());
        verify(network, never()).captureEvidence(any(), any(), any(), any(), any());
    }

    @Test void unknownOrTamperedEvidenceRemainsReconciliationRequiredWithoutLedgerEffect() throws Exception {
        Fixture f = fixture();
        ObjectNode evidence = (ObjectNode) evidence(f, "SETTLED_JOURNAL_COMMITTED", UUID.randomUUID(), null);
        evidence.put("evidence_hash", "0".repeat(64));
        when(network.evidence(any())).thenReturn(evidence);
        doNothing().when(network).claim(any()); doNothing().when(network).link(any());
        doNothing().when(network).fundsReserved(any()); doNothing().when(network).ready(any());
        recovery.recoverOnce();
        assertEquals("RECONCILIATION_REQUIRED", status(f.transfer));
        assertEquals(250L, balance(f.source, "reserved_balance_minor"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE transaction_id=?", Integer.class, f.transfer));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id=? AND operation_type IN ('CAPTURE','RELEASE')", Integer.class, f.transfer));
        verify(network, never()).captureEvidence(any(), any(), any(), any(), any());
    }

    @Test void unknownEvidenceRemainsReconciliationRequiredWithoutLedgerEffect() throws Exception {
        Fixture f = fixture();
        JsonNode evidence = evidence(f, "FUTURE_UNKNOWN_STATE", null, null);
        when(network.evidence(any())).thenReturn(evidence);
        doNothing().when(network).claim(any()); doNothing().when(network).link(any());
        doNothing().when(network).fundsReserved(any()); doNothing().when(network).ready(any());
        recovery.recoverOnce();
        assertEquals("RECONCILIATION_REQUIRED", status(f.transfer));
        assertEquals(250L, balance(f.source, "reserved_balance_minor"));
        assertEquals(1000L, balance(f.source, "posted_balance_minor"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE transaction_id=?", Integer.class, f.transfer));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id=? AND operation_type IN ('CAPTURE','RELEASE')", Integer.class, f.transfer));
        verify(network, never()).captureEvidence(any(), any(), any(), any(), any());
    }

    private Fixture fixture() {
        when(network.configured()).thenReturn(true);
        UUID transfer = UUID.randomUUID(), source = UUID.randomUUID(), destination = UUID.randomUUID(), reservation = UUID.randomUUID(), customer = UUID.randomUUID(), correlation = UUID.randomUUID();
        transfers.add(transfer); accounts.add(source); accounts.add(destination); customers.add(customer);
        jdbc.update("INSERT INTO public_customer(id,participant_id,synthetic_reference,api_token_hash) VALUES (?, 'BANCO_COSTA', ?, ?)", customer, "recovery-" + customer, "hash-" + customer);
        jdbc.update("INSERT INTO ledger_account(id,owner_ref,currency,posted_balance_minor,reserved_balance_minor,participant_id,customer_id) VALUES (?,?,'USD',1000,250,'BANCO_COSTA',?)", source, "recovery-source-" + source, customer);
        jdbc.update("INSERT INTO ledger_account(id,owner_ref,currency,posted_balance_minor,reserved_balance_minor,participant_id) VALUES (?,?,'USD',0,0,'BANCO_SIERRA')", destination, "recovery-destination-" + destination);
        jdbc.update("INSERT INTO balance_reservation(id,account_id,transfer_id,amount_minor,status,request_hash,currency,protocol_version,source_participant_id,payment_fingerprint) VALUES (?,?,?,250,'ACTIVE',repeat('a',64),'USD','p22-qr-v1',?,repeat('b',64))", reservation, source, transfer, SOURCE_PARTICIPANT);
        jdbc.update("INSERT INTO qr_reservation_operation(id,transfer_id,reservation_id,customer_id,source_participant_id,operation_type,idempotency_key,request_hash,result_status) VALUES (?,?,?,?,'00000000-0000-4000-8000-000000000101','RESERVE',?,repeat('c',64),'ACTIVE')", UUID.randomUUID(), transfer, reservation, customer, "reserve-" + transfer);
        UUID keyId = UUID.randomUUID();
        String qrPayloadHash = "d".repeat(64);
        jdbc.update("INSERT INTO qr_interbank_work(transfer_id,event_id,idempotency_key,source_participant_id,source_account_id,destination_participant_id,destination_account_id,amount_minor,currency,protocol_version,payment_fingerprint,correlation_id,reference,qr_kind,qr_payload_hash,qr_key_id) VALUES (?,?,?,?,?,?,?,250,'USD','p22-qr-v1',repeat('b',64),?,?,'STATIC',?,?)", transfer, UUID.randomUUID(), "work-" + transfer, SOURCE_PARTICIPANT, source, DESTINATION_PARTICIPANT, destination, correlation, "recovery", qrPayloadHash, keyId);
        Fixture fixture = new Fixture(transfer, source, destination, correlation, keyId, qrPayloadHash, null, null, null);
        when(owner.claim(any())).thenAnswer(invocation -> ownerClaim(invocation.getArgument(0)));
        return fixture;
    }

    private Fixture dynamicFixture(Instant expiresAt) {
        return dynamicFixture(expiresAt, null);
    }

    private Fixture dynamicFixture(Instant expiresAt, String requestedReference) {
        Fixture base = fixture();
        UUID payloadId = UUID.randomUUID();
        String qrReference = requestedReference == null ? "dynamic-" + base.transfer : requestedReference;
        int updated = jdbc.update("UPDATE qr_interbank_work SET qr_kind='DYNAMIC', qr_payload_id=?, qr_expires_at=?, qr_reference=? WHERE transfer_id=?",
                payloadId, java.sql.Timestamp.from(expiresAt), qrReference, base.transfer);
        assertEquals(1, updated);
        return new Fixture(base.transfer, base.source, base.destination, base.correlation, base.keyId,
                base.qrPayloadHash, payloadId, expiresAt, qrReference);
    }

    private JsonNode evidence(Fixture f, String state, UUID journal, UUID decision) throws Exception {
        return evidence(f, state, journal, decision, null);
    }

    private JsonNode evidence(Fixture f, String state, UUID journal, UUID decision, String evidenceExpiryText) throws Exception {
        ObjectNode n = mapper.createObjectNode();
        n.put("protocol_version", "p22-qr-v1"); n.put("transfer_id", f.transfer.toString()); n.put("state", state);
        n.put("source_participant_id", SOURCE_PARTICIPANT.toString()); n.put("source_account_id", f.source.toString());
        n.put("destination_participant_id", DESTINATION_PARTICIPANT.toString()); n.put("destination_account_id", f.destination.toString());
        n.put("clearing_account_id", RECEIVER_CLEARING.toString()); n.put("amount_minor", 250); n.put("currency", "USD");
        n.put("payment_fingerprint", "b".repeat(64));
        String qrKind = f.qrPayloadId == null ? "STATIC" : "DYNAMIC";
        String qrPayloadId = f.qrPayloadId == null ? "" : f.qrPayloadId.toString();
        String expiryForClaim = f.qrExpiresAt == null ? ""
                : evidenceExpiryText == null ? networkRfc3339Nano(f.qrExpiresAt) : evidenceExpiryText;
        String expiryAndReference = expiryForClaim + "|" + (f.qrReference == null ? "" : f.qrReference);
        n.put("claim_digest", digest(String.join("|", "p22-qr-v1", f.transfer.toString(), "work-" + f.transfer,
                SOURCE_PARTICIPANT.toString(), DESTINATION_PARTICIPANT.toString(), f.source.toString(), f.destination.toString(),
                RECEIVER_CLEARING.toString(), "250", "USD", "b".repeat(64), f.correlation.toString(), qrKind,
                f.qrPayloadHash, qrPayloadId, f.keyId.toString(), expiryAndReference)));
        n.put("instruction_request_hash", digest(String.join(":", SOURCE_PARTICIPANT.toString(), DESTINATION_PARTICIPANT.toString(), f.destination.toString(), RECEIVER_CLEARING.toString(), "250", "USD")));
        n.put("correlation_id", f.correlation.toString());
        if (journal != null) { n.put("request_hash", n.path("instruction_request_hash").asText()); n.put("journal_id", journal.toString()); n.put("journal_created_at", Instant.now().toString()); }
        if (decision != null) { n.put("decision_id", decision.toString()); n.put("decision_source", "NETWORK_ON_REQUEST"); n.put("authorization_reference", "test"); n.put("journal_created_at", "0001-01-01T00:00:00Z"); }
        n.put("payer_capture", "NOT_PROVEN");
        n.put("qr_kind", qrKind); n.put("qr_payload_hash", f.qrPayloadHash); n.put("qr_key_id", f.keyId.toString());
        if (f.qrPayloadId != null) n.put("qr_payload_id", f.qrPayloadId.toString());
        if (f.qrExpiresAt != null) n.put("qr_expires_at", evidenceExpiryText == null ? networkRfc3339Nano(f.qrExpiresAt) : evidenceExpiryText);
        if (f.qrReference != null) n.put("qr_reference", f.qrReference);
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(goJsonBytes(n));
        n.put("evidence_hash", HexFormat.of().formatHex(digest));
        return n;
    }
    private JsonNode ownerClaim(JdbcQrInterbankWorkRepository.LeasedWork work) {
        ObjectNode claim = mapper.createObjectNode();
        claim.put("status", "CLAIMED");
        claim.put("transferId", work.transferId().toString()); claim.put("idempotencyKey", work.idempotencyKey());
        claim.put("destinationParticipantId", work.destinationParticipantId().toString());
        claim.put("destinationAccountId", work.destinationAccountId().toString()); claim.put("keyId", work.qrKeyId().toString());
        claim.put("kind", work.qrKind()); claim.put("payloadHash", work.qrPayloadHash());
        if (work.qrPayloadId() != null) claim.put("payloadId", work.qrPayloadId().toString());
        if (work.qrReference() != null) claim.put("reference", work.qrReference());
        if (work.qrExpiresAt() != null) claim.put("expiresAt", work.qrExpiresAt().toString());
        claim.put("amountMinor", work.amountMinor()); claim.put("currency", work.currency());
        return claim;
    }
    private void refreshEvidenceHash(ObjectNode evidence) throws Exception {
        evidence.remove("evidence_hash");
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(goJsonBytes(evidence));
        evidence.put("evidence_hash",HexFormat.of().formatHex(digest));
        org.junit.jupiter.api.Assertions.assertTrue(productionCanonicalEvidenceHash(evidence),
                "production canonical evidence hash rejected " + evidence.path("authorization_reference").asText());
    }
    private byte[] productionGoJsonBytes(JsonNode evidence) throws Exception {
        var method = QrInterbankRecoveryService.class.getDeclaredMethod("goCompatibleEvidenceJson", JsonNode.class);
        method.setAccessible(true);
        return (byte[]) method.invoke(recovery, evidence);
    }
    private boolean productionCanonicalEvidenceHash(JsonNode evidence) throws Exception {
        var method = QrInterbankRecoveryService.class.getDeclaredMethod("canonicalEvidenceHash", JsonNode.class);
        method.setAccessible(true);
        return (boolean) method.invoke(recovery, evidence);
    }
    private byte[] goJsonBytes(JsonNode evidence) throws Exception {
        String json = mapper.writeValueAsString(evidence)
                .replace("&", "\\u0026")
                .replace("<", "\\u003c")
                .replace(">", "\\u003e")
                .replace(String.valueOf((char) 0x2028), "\\u2028")
                .replace(String.valueOf((char) 0x2029), "\\u2029");
        return json.getBytes(StandardCharsets.UTF_8);
    }
    private String networkRfc3339Nano(Instant value) {
        String text = value.toString();
        int fraction = text.indexOf('.');
        if (fraction < 0) return text;
        int zone = text.indexOf('Z', fraction);
        if (zone < 0) return text;
        int end = zone;
        while (end > fraction + 1 && text.charAt(end - 1) == '0') end--;
        return text.substring(0, end) + text.substring(zone);
    }
    private String digest(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
    }
    private String status(UUID transfer) { return jdbc.queryForObject("SELECT status FROM qr_interbank_work WHERE transfer_id=?", String.class, transfer); }
    private String lastError(UUID transfer) { return jdbc.queryForObject("SELECT last_error FROM qr_interbank_work WHERE transfer_id=?", String.class, transfer); }
    private long balance(UUID account, String field) { return jdbc.queryForObject("SELECT " + field + " FROM ledger_account WHERE id=?", Long.class, account); }
    private record Fixture(UUID transfer, UUID source, UUID destination, UUID correlation, UUID keyId, String qrPayloadHash,
                           UUID qrPayloadId, Instant qrExpiresAt, String qrReference) {}
}
