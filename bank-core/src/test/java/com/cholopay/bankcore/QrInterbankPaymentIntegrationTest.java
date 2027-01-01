package com.cholopay.bankcore;

import com.cholopay.bankcore.service.CholoKeyDirectoryClient;
import com.cholopay.bankcore.service.CholoKeyService;
import com.cholopay.bankcore.service.QrOwnerPreviewClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Tag("integration")
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "BANK_API_TOKEN=test-token",
        "cholopay.participant-id=BANCO_COSTA",
        "PARTICIPANT_UUID=00000000-0000-4000-8000-000000000101",
        "NETWORK_ID=00000000-0000-4000-8000-000000000201",
        "cholopay.qr-reservations-enabled=true",
        "cholopay.qr-reservations.interbank-clearing-account-id=00000000-0000-4000-8000-000000000004",
        "cholopay.qr-recovery.poll-delay-ms=3600000",
        "cholopay.qr-network.base-url=http://127.0.0.1:1",
        "cholopay.qr-network.hmac-secret=test-hmac",
        "cholopay.qr-network.participant-token=test-qr-participant"
})
class QrInterbankPaymentIntegrationTest {
    private static final UUID DESTINATION_PARTICIPANT = UUID.fromString("00000000-0000-4000-8000-000000000102");
    private static final UUID DESTINATION_NETWORK = UUID.fromString("00000000-0000-4000-8000-000000000202");
    private static final UUID PAYER_CLEARING_ACCOUNT = UUID.fromString("00000000-0000-4000-8000-000000000004");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @MockBean CholoKeyDirectoryClient directory;
    @MockBean QrOwnerPreviewClient ownerPreviews;

    private final List<UUID> customers = new ArrayList<>();
    private final List<UUID> accounts = new ArrayList<>();
    private final List<UUID> qrPayloads = new ArrayList<>();
    private final List<String> idempotencyKeys = new ArrayList<>();

    @AfterEach
    void cleanup() {
        if (!accounts.isEmpty()) {
            String placeholders = String.join(",", java.util.Collections.nCopies(accounts.size(), "?"));
            Boolean workTableExists = jdbc.queryForObject("SELECT to_regclass('qr_interbank_work') IS NOT NULL", Boolean.class);
            if (Boolean.TRUE.equals(workTableExists)) {
                jdbc.update("DELETE FROM qr_interbank_work WHERE source_account_id IN (" + placeholders + ")", accounts.toArray());
            }
            List<UUID> transferIds = jdbc.query("SELECT DISTINCT transfer_id FROM balance_reservation WHERE account_id IN (" + placeholders + ")",
                    (rs, row) -> rs.getObject(1, UUID.class), accounts.toArray());
            if (!transferIds.isEmpty()) {
                String transferPlaceholders = String.join(",", java.util.Collections.nCopies(transferIds.size(), "?"));
                jdbc.update("DELETE FROM qr_reservation_operation WHERE transfer_id IN (" + transferPlaceholders + ")", transferIds.toArray());
                jdbc.update("DELETE FROM balance_reservation WHERE transfer_id IN (" + transferPlaceholders + ")", transferIds.toArray());
            }
            jdbc.update("DELETE FROM ledger_account WHERE id IN (" + placeholders + ")", accounts.toArray());
        }
        if (!qrPayloads.isEmpty()) {
            String placeholders = String.join(",", java.util.Collections.nCopies(qrPayloads.size(), "?"));
            jdbc.update("DELETE FROM public_cholokey_qr_dynamic WHERE payload_id IN (" + placeholders + ")", qrPayloads.toArray());
        }
        if (!customers.isEmpty()) {
            String placeholders = String.join(",", java.util.Collections.nCopies(customers.size(), "?"));
            jdbc.update("DELETE FROM public_customer WHERE id IN (" + placeholders + ")", customers.toArray());
        }
    }

    @ParameterizedTest(name = "concurrent replay: {0}")
    @ValueSource(booleans = {false, true})
    void remoteQrPaymentPersistsOnePendingReservationAndReplaysItsIdentity(boolean concurrent) throws Exception {
        JsonNode payer = onboard("qr-interbank-payer-" + UUID.randomUUID());
        String customerToken = payer.path("access_token").asText();
        UUID sourceAccount = UUID.fromString(payer.path("accounts").get(0).path("account_id").asText());
        jdbc.update("UPDATE ledger_account SET posted_balance_minor=1000 WHERE id=?", sourceAccount);
        jdbc.update("INSERT INTO ledger_account(id,owner_ref,currency,posted_balance_minor,reserved_balance_minor,participant_id) VALUES (?,?, 'USD',0,0,'BANCO_COSTA') ON CONFLICT (id) DO NOTHING",
                PAYER_CLEARING_ACCOUNT, "synthetic-qr-interbank-clearing-costa");

        UUID destinationAccount = UUID.randomUUID();
        jdbc.update("INSERT INTO ledger_account(id,owner_ref,currency,posted_balance_minor,reserved_balance_minor,participant_id) VALUES (?,?,'USD',0,0,'BANCO_SIERRA')",
                destinationAccount, "qr-interbank-destination-" + destinationAccount);
        accounts.add(destinationAccount);
        UUID keyId = UUID.randomUUID();
        UUID payloadId = UUID.randomUUID();
        // Test fixtures model the canonical expiry precision emitted by the QR issuer.
        Instant expiresAt = Instant.now().plusSeconds(300).truncatedTo(ChronoUnit.MICROS);
        String reference = "qr-interbank-" + UUID.randomUUID();
        String payload = dynamicPayload(payloadId, keyId, 250, reference, expiresAt);
        qrPayloads.add(payloadId);
        jdbc.update("INSERT INTO public_cholokey_qr_dynamic(payload_id,key_id,payload_hash,amount_minor,reference,expires_at) VALUES (?,?,?,?,?,?)",
                payloadId, keyId, sha256(payload), 250, reference, java.sql.Timestamp.from(expiresAt));
        when(directory.get(any(UUID.class))).thenReturn(new CholoKeyDirectoryClient.DirectoryEntry(
                keyId, DESTINATION_NETWORK, DESTINATION_PARTICIPANT, "email", "receiver@example.test",
                destinationAccount.toString(), "PERSONAL", "ACTIVE", 1));

        String idempotencyKey = "wallet-qr-interbank-" + UUID.randomUUID();
        idempotencyKeys.add(idempotencyKey);
        String internalKey = internalKey(customerToken, idempotencyKey);
        Callable<JsonNode> submit = () -> {
            var response = pay(customerToken, idempotencyKey, sourceAccount, payload)
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.state").value("PENDING"))
                    .andExpect(jsonPath("$.journal_id").doesNotExist())
                    .andReturn();
            return mapper.readTree(response.getResponse().getContentAsString());
        };
        JsonNode first;
        JsonNode replay;
        if (concurrent) {
            var barrier = new CyclicBarrier(2);
            Callable<JsonNode> submitTogether = () -> {
                barrier.await(5, TimeUnit.SECONDS);
                return submit.call();
            };
            var executor = Executors.newFixedThreadPool(2);
            try {
                var firstAttempt = executor.submit(submitTogether);
                var secondAttempt = executor.submit(submitTogether);
                first = firstAttempt.get(15, TimeUnit.SECONDS);
                replay = secondAttempt.get(15, TimeUnit.SECONDS);
            } finally {
                executor.shutdownNow();
            }
        } else {
            first = submit.call();
            replay = submit.call();
        }

        UUID transferId = UUID.fromString(first.path("transfer_id").asText());
        // The durable replay must remain recoverable even when the dynamic payload expires afterward.
        jdbc.update("UPDATE public_cholokey_qr_dynamic SET expires_at=? WHERE payload_id=?", java.sql.Timestamp.from(Instant.now().minusSeconds(1)), payloadId);
        var expiredReplayResponse = pay(customerToken, idempotencyKey, sourceAccount, payload)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.state").value("PENDING"))
                .andReturn();
        JsonNode expiredReplay = mapper.readTree(expiredReplayResponse.getResponse().getContentAsString());
        assertNotNull(first.path("event_id").asText(null));
        assertEquals(transferId, UUID.fromString(replay.path("transfer_id").asText()));
        assertEquals(transferId, UUID.fromString(expiredReplay.path("transfer_id").asText()));
        assertEquals(first.path("event_id").asText(), expiredReplay.path("event_id").asText());
        assertEquals(first.path("event_id").asText(), replay.path("event_id").asText());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM balance_reservation WHERE transfer_id=? AND status='ACTIVE' AND payment_fingerprint IS NOT NULL", Integer.class, transferId));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id=? AND operation_type='RESERVE' AND idempotency_key=?", Integer.class, transferId, internalKey));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM qr_interbank_work WHERE transfer_id=? AND idempotency_key=? AND status='PENDING'", Integer.class, transferId, internalKey));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM qr_interbank_work WHERE transfer_id=? AND qr_kind='DYNAMIC' AND qr_payload_id=? AND qr_payload_hash=? AND qr_reference=?", Integer.class, transferId, payloadId, sha256(payload), reference));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE transaction_id=?", Integer.class, transferId));
        assertEquals(1000L, jdbc.queryForObject("SELECT posted_balance_minor FROM ledger_account WHERE id=?", Long.class, sourceAccount));
        assertEquals(250L, jdbc.queryForObject("SELECT reserved_balance_minor FROM ledger_account WHERE id=?", Long.class, sourceAccount));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM public_cholokey_qr_dynamic WHERE payload_id=? AND consumed_at IS NOT NULL", Integer.class, payloadId));
        mvc.perform(get("/v1/accounts/" + sourceAccount + "/balance").header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available_balance_minor").value(750));
    }

    @Test
    void remoteStaticQrPaymentDoesNotRequireLocalOwnerPayloadRegistration() throws Exception {
        JsonNode payer = onboard("qr-interbank-static-payer-" + UUID.randomUUID());
        String customerToken = payer.path("access_token").asText();
        UUID sourceAccount = UUID.fromString(payer.path("accounts").get(0).path("account_id").asText());
        jdbc.update("UPDATE ledger_account SET posted_balance_minor=1000 WHERE id=?", sourceAccount);
        jdbc.update("INSERT INTO ledger_account(id,owner_ref,currency,posted_balance_minor,reserved_balance_minor,participant_id) VALUES (?,?, 'USD',0,0,'BANCO_COSTA') ON CONFLICT (id) DO NOTHING",
                PAYER_CLEARING_ACCOUNT, "synthetic-qr-interbank-clearing-costa");

        UUID destinationAccount = UUID.randomUUID();
        jdbc.update("INSERT INTO ledger_account(id,owner_ref,currency,posted_balance_minor,reserved_balance_minor,participant_id) VALUES (?,?,'USD',0,0,'BANCO_SIERRA')",
                destinationAccount, "qr-interbank-static-destination-" + destinationAccount);
        accounts.add(destinationAccount);
        UUID keyId = UUID.randomUUID();
        String payload = staticPayload(keyId);
        when(directory.get(any(UUID.class))).thenReturn(new CholoKeyDirectoryClient.DirectoryEntry(
                keyId, DESTINATION_NETWORK, DESTINATION_PARTICIPANT, "random", "static-qr",
                destinationAccount.toString(), "PERSONAL", "ACTIVE", 1));

        when(ownerPreviews.preview(DESTINATION_PARTICIPANT, keyId, payload)).thenReturn(
                new CholoKeyService.Preview(DESTINATION_PARTICIPANT, "BANCO_SIERRA", keyId, sha256(payload),
                        "static-qr", "STATIC", null, "USD", null));
        String idempotencyKey = "wallet-qr-interbank-static-" + UUID.randomUUID();
        idempotencyKeys.add(idempotencyKey);
        var response = mvc.perform(post("/v1/qr/payments").header("Authorization", "Bearer " + customerToken)
                        .header("Idempotency-Key", idempotencyKey).contentType("application/json")
                        .content(mapper.writeValueAsString(Map.of("source_account_id", sourceAccount,
                                "payload", payload, "amount_minor", 250))))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.state").value("PENDING"))
                .andReturn();
        JsonNode payment = mapper.readTree(response.getResponse().getContentAsString());
        UUID transferId = UUID.fromString(payment.path("transfer_id").asText());

        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM public_cholokey_qr_static WHERE payload_hash=?",
                Integer.class, sha256(payload)));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM qr_interbank_work WHERE transfer_id=? AND qr_kind='STATIC' AND qr_payload_hash=?",
                Integer.class, transferId, sha256(payload)));
        assertEquals(250L, jdbc.queryForObject("SELECT reserved_balance_minor FROM ledger_account WHERE id=?", Long.class, sourceAccount));
        verify(ownerPreviews).preview(DESTINATION_PARTICIPANT, keyId, payload);

        doThrow(new QrOwnerPreviewClient.PreviewUnavailableException())
                .when(ownerPreviews).preview(DESTINATION_PARTICIPANT, keyId, payload);
        var replay = mvc.perform(post("/v1/qr/payments").header("Authorization", "Bearer " + customerToken)
                        .header("Idempotency-Key", idempotencyKey).contentType("application/json")
                        .content(mapper.writeValueAsString(Map.of("source_account_id", sourceAccount,
                                "payload", payload, "amount_minor", 250))))
                .andExpect(status().isAccepted()).andReturn();
        assertEquals(transferId, UUID.fromString(mapper.readTree(replay.getResponse().getContentAsString())
                .path("transfer_id").asText()));
        verify(ownerPreviews).preview(DESTINATION_PARTICIPANT, keyId, payload);

        mvc.perform(post("/v1/qr/payments").header("Authorization", "Bearer " + customerToken)
                        .header("Idempotency-Key", idempotencyKey).contentType("application/json")
                        .content(mapper.writeValueAsString(Map.of("source_account_id", sourceAccount,
                                "payload", payload, "amount_minor", 251))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("idempotency_conflict"))
                .andExpect(jsonPath("$.transfer_id").doesNotExist());
        mvc.perform(get("/v1/qr/reservations/" + transferId).header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.journal_id").doesNotExist());
        mvc.perform(get("/v1/accounts/" + sourceAccount + "/balance").header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance_minor").value(1000))
                .andExpect(jsonPath("$.available_balance_minor").value(750));
    }

    @Test
    void rejectedOrUnavailableRemoteStaticQrDoesNotReserveFunds() throws Exception {
        JsonNode payer = onboard("qr-interbank-static-validation-payer-" + UUID.randomUUID());
        String customerToken = payer.path("access_token").asText();
        UUID sourceAccount = UUID.fromString(payer.path("accounts").get(0).path("account_id").asText());
        jdbc.update("UPDATE ledger_account SET posted_balance_minor=1000 WHERE id=?", sourceAccount);
        jdbc.update("INSERT INTO ledger_account(id,owner_ref,currency,posted_balance_minor,reserved_balance_minor,participant_id) VALUES (?,?, 'USD',0,0,'BANCO_COSTA') ON CONFLICT (id) DO NOTHING",
                PAYER_CLEARING_ACCOUNT, "synthetic-qr-interbank-clearing-costa");
        UUID destinationAccount = UUID.randomUUID();
        jdbc.update("INSERT INTO ledger_account(id,owner_ref,currency,posted_balance_minor,reserved_balance_minor,participant_id) VALUES (?,?,'USD',0,0,'BANCO_SIERRA')",
                destinationAccount, "qr-interbank-static-validation-destination-" + destinationAccount);
        accounts.add(destinationAccount);
        UUID keyId = UUID.randomUUID();
        String payload = staticPayload(keyId);
        when(directory.get(any(UUID.class))).thenReturn(new CholoKeyDirectoryClient.DirectoryEntry(
                keyId, DESTINATION_NETWORK, DESTINATION_PARTICIPANT, "random", "static-qr",
                destinationAccount.toString(), "PERSONAL", "ACTIVE", 1));
        when(ownerPreviews.preview(DESTINATION_PARTICIPANT, keyId, payload))
                .thenThrow(new QrOwnerPreviewClient.OwnerQrRejectedException())
                .thenThrow(new QrOwnerPreviewClient.PreviewUnavailableException());

        mvc.perform(staticPay(customerToken, "wallet-qr-static-rejected-" + UUID.randomUUID(), sourceAccount, payload))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("qr_invalid"));
        mvc.perform(staticPay(customerToken, "wallet-qr-static-unavailable-" + UUID.randomUUID(), sourceAccount, payload))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("preview_unavailable"));

        assertEquals(1000L, jdbc.queryForObject("SELECT posted_balance_minor FROM ledger_account WHERE id=?", Long.class, sourceAccount));
        assertEquals(0L, jdbc.queryForObject("SELECT reserved_balance_minor FROM ledger_account WHERE id=?", Long.class, sourceAccount));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM balance_reservation WHERE account_id=?", Integer.class, sourceAccount));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM qr_interbank_work WHERE source_account_id=?", Integer.class, sourceAccount));
    }

    @Test
    void generatedDynamicQrPayloadUsesTheSameExpiryPrecisionAsDurableState() throws Exception {
        JsonNode owner = onboard("qr-expiry-precision-" + UUID.randomUUID());
        String ownerToken = owner.path("access_token").asText();
        UUID ownerAccount = UUID.fromString(owner.path("accounts").get(0).path("account_id").asText());
        UUID keyId = UUID.randomUUID();
        when(directory.get(any(UUID.class))).thenReturn(new CholoKeyDirectoryClient.DirectoryEntry(
                keyId, UUID.fromString("00000000-0000-4000-8000-000000000201"),
                UUID.fromString("00000000-0000-4000-8000-000000000101"), "random", "expiry-key",
                ownerAccount.toString(), "PERSONAL", "ACTIVE", 1));

        Instant requestedExpiry = Instant.parse("2035-01-01T00:00:00.123456789Z");
        String reference = "qr-expiry-precision-" + UUID.randomUUID();
        String response = mvc.perform(post("/v1/keys/" + keyId + "/qr/dynamic")
                        .header("Authorization", "Bearer " + ownerToken).contentType("application/json")
                        .content(mapper.writeValueAsString(Map.of("amountMinor", 250, "reference", reference,
                                "expiresAt", requestedExpiry.toString()))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String payload = mapper.readTree(response).path("payload").asText();
        JsonNode qr = mapper.readTree(Base64.getUrlDecoder().decode(payload.substring("cholokey.qr.v1.".length())));
        UUID payloadId = UUID.fromString(qr.path("payload_id").asText());
        qrPayloads.add(payloadId);
        Instant payloadExpiry = Instant.parse(qr.path("expires_at").asText());
        Instant durableExpiry = jdbc.queryForObject("SELECT expires_at FROM public_cholokey_qr_dynamic WHERE payload_id=?",
                (rs, row) -> rs.getTimestamp(1).toInstant(), payloadId);

        assertEquals(durableExpiry, payloadExpiry, "QR payload expiry must exactly match its durable owner-bank value");
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder staticPay(String token, String key, UUID sourceAccount, String payload) throws Exception {
        return post("/v1/qr/payments").header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", key).contentType("application/json")
                .content(mapper.writeValueAsString(Map.of("source_account_id", sourceAccount,
                        "payload", payload, "amount_minor", 250)));
    }

    private org.springframework.test.web.servlet.ResultActions pay(String token, String key, UUID sourceAccount, String payload) throws Exception {
        return mvc.perform(post("/v1/qr/payments").header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", key).contentType("application/json")
                .content(mapper.writeValueAsString(Map.of("source_account_id", sourceAccount, "payload", payload))));
    }

    private JsonNode onboard(String reference) throws Exception {
        JsonNode customer = mapper.readTree(mvc.perform(post("/v1/customers").header("Authorization", "Bearer test-token")
                        .contentType("application/json").content("{\"synthetic_reference\":\"" + reference + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        UUID customerId = UUID.fromString(customer.path("customer_id").asText());
        customers.add(customerId);
        UUID sourceAccount = UUID.fromString(customer.path("accounts").get(0).path("account_id").asText());
        accounts.add(sourceAccount);
        return customer;
    }

    private String dynamicPayload(UUID payloadId, UUID keyId, long amount, String reference, Instant expiresAt) throws Exception {
        Map<String, Object> value = Map.of("version", "1", "kind", "DYNAMIC", "synthetic", true,
                "payload_id", payloadId, "key_id", keyId, "amount_minor", amount,
                "reference", reference, "expires_at", expiresAt.toString());
        return "cholokey.qr.v1." + Base64.getUrlEncoder().withoutPadding().encodeToString(mapper.writeValueAsBytes(value));
    }

    private String staticPayload(UUID keyId) throws Exception {
        Map<String, Object> value = Map.of("version", "1", "kind", "STATIC", "synthetic", true,
                "key_id", keyId, "key_type", "RANDOM");
        return "cholokey.qr.v1." + Base64.getUrlEncoder().withoutPadding().encodeToString(mapper.writeValueAsBytes(value));
    }

    private String internalKey(String customerToken, String key) {
        return "public-qr:" + sha256("BANCO_COSTA:" + com.cholopay.bankcore.service.JdbcPublicAccountService.hashToken(customerToken) + ":" + key);
    }

    private String sha256(String value) {
        try { return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }

}
