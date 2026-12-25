package com.cholopay.bankcore;

import com.cholopay.bankcore.service.CholoKeyDirectoryClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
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
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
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
        "PARTICIPANT_UUID=00000000-0000-4000-8000-000000000011",
        "NETWORK_ID=00000000-0000-4000-8000-000000000021"
})
class CholoKeyPaymentIntegrationTest {
    private static final UUID DESTINATION_PARTICIPANT = UUID.fromString("00000000-0000-4000-8000-000000000012");
    private static final UUID DESTINATION_NETWORK = UUID.fromString("00000000-0000-4000-8000-000000000022");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @MockBean CholoKeyDirectoryClient directory;

    private final List<UUID> createdCustomers = new ArrayList<>();
    private final List<UUID> createdAccounts = new ArrayList<>();
    private final List<UUID> qrPayloads = new ArrayList<>();
    private final List<String> staticPayloadHashes = new ArrayList<>();

    @AfterEach
    void cleanup() {
        if (!createdAccounts.isEmpty()) {
            String accountIds = String.join(",", java.util.Collections.nCopies(createdAccounts.size(), "?"));
            List<UUID> journalIds = jdbc.query("SELECT DISTINCT j.id FROM journal j JOIN journal_entry e ON e.journal_id = j.id WHERE e.account_id IN (" + accountIds + ")",
                    (rs, row) -> rs.getObject(1, UUID.class), createdAccounts.toArray());
            List<UUID> transferIds = jdbc.query("SELECT DISTINCT j.transaction_id FROM journal j JOIN journal_entry e ON e.journal_id = j.id WHERE e.account_id IN (" + accountIds + ")",
                    (rs, row) -> rs.getObject(1, UUID.class), createdAccounts.toArray());
            if (!transferIds.isEmpty()) {
                String ids = String.join(",", java.util.Collections.nCopies(transferIds.size(), "?"));
                jdbc.update("DELETE FROM inter_network_outbox WHERE aggregate_id IN (" + ids + ")", transferIds.toArray());
                jdbc.update("DELETE FROM balance_reservation WHERE transfer_id IN (" + ids + ")", transferIds.toArray());
            }
            if (!journalIds.isEmpty()) {
                String ids = String.join(",", java.util.Collections.nCopies(journalIds.size(), "?"));
                jdbc.update("DELETE FROM journal_entry WHERE journal_id IN (" + ids + ")", journalIds.toArray());
                jdbc.update("DELETE FROM journal WHERE id IN (" + ids + ")", journalIds.toArray());
            }
        }
        if (!qrPayloads.isEmpty()) {
            String ids = String.join(",", java.util.Collections.nCopies(qrPayloads.size(), "?"));
            jdbc.update("DELETE FROM public_cholokey_qr_dynamic WHERE payload_id IN (" + ids + ")", qrPayloads.toArray());
        }
        if (!staticPayloadHashes.isEmpty()) {
            String hashes = String.join(",", java.util.Collections.nCopies(staticPayloadHashes.size(), "?"));
            jdbc.update("DELETE FROM public_cholokey_qr_static WHERE payload_hash IN (" + hashes + ")", staticPayloadHashes.toArray());
        }
        if (!createdAccounts.isEmpty()) {
            String ids = String.join(",", java.util.Collections.nCopies(createdAccounts.size(), "?"));
            jdbc.update("DELETE FROM ledger_account WHERE id IN (" + ids + ")", createdAccounts.toArray());
        }
        if (!createdCustomers.isEmpty()) {
            String ids = String.join(",", java.util.Collections.nCopies(createdCustomers.size(), "?"));
            jdbc.update("DELETE FROM public_customer WHERE id IN (" + ids + ")", createdCustomers.toArray());
        }
    }

    @Test
    void verifyingDynamicQrDoesNotConsumeIt() throws Exception {
        UUID keyId = UUID.randomUUID();
        UUID payloadId = UUID.randomUUID();
        Instant expiresAt = Instant.now().plusSeconds(300);
        String payload = dynamicPayload(payloadId, keyId, 250, "verify-only", expiresAt);
        qrPayloads.add(payloadId);
        jdbc.update("INSERT INTO public_cholokey_qr_dynamic(payload_id, key_id, payload_hash, amount_minor, reference, expires_at) VALUES (?, ?, ?, ?, ?, ?)",
                payloadId, keyId, sha256(payload), 250, "verify-only", java.sql.Timestamp.from(expiresAt));
        when(directory.get(any(UUID.class))).thenReturn(new CholoKeyDirectoryClient.DirectoryEntry(
                keyId, DESTINATION_NETWORK, DESTINATION_PARTICIPANT, "email", "receiver@example.test",
                UUID.randomUUID().toString(), "PERSONAL", "ACTIVE", 1));
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/v1/qr/verify").contentType("application/json")
                            .content(mapper.writeValueAsString(Map.of("payload", payload))))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(true));
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM public_cholokey_qr_dynamic WHERE payload_id=? AND consumed_at IS NOT NULL", Integer.class, payloadId));
    }

    @Test
    void customerCanPayVerifiedDynamicQrThroughTheInterNetworkTransferPath() throws Exception {
        JsonNode payer = onboard("qr-payer-" + UUID.randomUUID());
        String customerToken = payer.path("access_token").asText();
        UUID sourceAccount = account(payer);
        seed(sourceAccount, 1000);
        UUID destinationAccount = UUID.randomUUID();
        jdbc.update("INSERT INTO ledger_account(id, owner_ref, currency, posted_balance_minor, reserved_balance_minor, participant_id) VALUES (?, 'qr-destination', 'USD', 0, 0, 'BANCO_SIERRA')", destinationAccount);
        createdAccounts.add(destinationAccount);

        UUID keyId = UUID.randomUUID();
        UUID payloadId = UUID.randomUUID();
        String reference = "qr-payment-" + UUID.randomUUID();
        Instant expiresAt = Instant.now().plusSeconds(300);
        String payload = dynamicPayload(payloadId, keyId, 250, reference, expiresAt);
        String payloadHash = sha256(payload);
        qrPayloads.add(payloadId);
        jdbc.update("INSERT INTO public_cholokey_qr_dynamic(payload_id, key_id, payload_hash, amount_minor, reference, expires_at) VALUES (?, ?, ?, ?, ?, ?)",
                payloadId, keyId, payloadHash, 250, reference, java.sql.Timestamp.from(expiresAt));
        when(directory.get(any(UUID.class))).thenReturn(new CholoKeyDirectoryClient.DirectoryEntry(
                keyId, DESTINATION_NETWORK, DESTINATION_PARTICIPANT, "email", "receiver@example.test",
                destinationAccount.toString(), "PERSONAL", "ACTIVE", 1));

        mvc.perform(post("/v1/qr/verify").contentType("application/json")
                        .content(mapper.writeValueAsString(Map.of("payload", payload))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(true));
        String idempotencyKey = "wallet-qr-" + UUID.randomUUID();
        JsonNode first = mapper.readTree(pay(customerToken, idempotencyKey, sourceAccount, payload)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.transfer_id").isNotEmpty())
                .andExpect(jsonPath("$.event_id").isNotEmpty())
                .andExpect(jsonPath("$.state").value("PENDING"))
                .andExpect(jsonPath("$.amount_minor").value(250))
                .andExpect(jsonPath("$.currency").value("USD"))
                .andExpect(jsonPath("$.reference").value(reference))
                .andReturn().getResponse().getContentAsString());
        UUID transferId = UUID.fromString(first.path("transfer_id").asText());
        jdbc.update("UPDATE inter_network_outbox SET payload = ?::jsonb WHERE aggregate_id = ?",
                mapper.writeValueAsString(Map.of(
                        "source_participant_id", "00000000-0000-4000-8000-000000000011",
                        "destination_participant_id", DESTINATION_PARTICIPANT.toString(),
                        "amount_minor", 250,
                        "currency", "USD",
                        "route_kind", "INTER_NETWORK",
                        "source_network_id", "00000000-0000-4000-8000-000000000021",
                        "destination_network_id", DESTINATION_NETWORK.toString())), transferId);
        JsonNode replay = mapper.readTree(pay(customerToken, idempotencyKey, sourceAccount, payload)
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString());
        assertEquals(first.path("transfer_id").asText(), replay.path("transfer_id").asText());
        assertEquals(first.path("event_id").asText(), replay.path("event_id").asText());
        pay(customerToken, "wallet-qr-different-" + UUID.randomUUID(), sourceAccount, payload)
                .andExpect(status().isConflict());

        mvc.perform(get("/v1/accounts/" + sourceAccount + "/balance")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available_balance_minor").value(750));
    }

    @Test
    void insufficientFundsRollsBackDynamicQrConsumptionForSameKeyRetry() throws Exception {
        JsonNode payer = onboard("qr-rollback-" + UUID.randomUUID());
        String customerToken = payer.path("access_token").asText();
        UUID sourceAccount = account(payer);
        UUID destinationAccount = UUID.randomUUID();
        jdbc.update("INSERT INTO ledger_account(id, owner_ref, currency, posted_balance_minor, reserved_balance_minor, participant_id) VALUES (?, 'qr-rollback-destination', 'USD', 0, 0, 'BANCO_SIERRA')", destinationAccount);
        createdAccounts.add(destinationAccount);

        UUID keyId = UUID.randomUUID();
        UUID payloadId = UUID.randomUUID();
        String reference = "qr-rollback-" + UUID.randomUUID();
        Instant expiresAt = Instant.now().plusSeconds(300);
        String payload = dynamicPayload(payloadId, keyId, 250, reference, expiresAt);
        qrPayloads.add(payloadId);
        jdbc.update("INSERT INTO public_cholokey_qr_dynamic(payload_id, key_id, payload_hash, amount_minor, reference, expires_at) VALUES (?, ?, ?, ?, ?, ?)",
                payloadId, keyId, sha256(payload), 250, reference, java.sql.Timestamp.from(expiresAt));
        when(directory.get(any(UUID.class))).thenReturn(new CholoKeyDirectoryClient.DirectoryEntry(
                keyId, DESTINATION_NETWORK, DESTINATION_PARTICIPANT, "email", "receiver@example.test",
                destinationAccount.toString(), "PERSONAL", "ACTIVE", 1));

        String idempotencyKey = "wallet-qr-rollback-" + UUID.randomUUID();
        pay(customerToken, idempotencyKey, sourceAccount, payload).andExpect(status().isUnprocessableEntity());
        mvc.perform(get("/v1/accounts/" + sourceAccount + "/balance")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available_balance_minor").value(0));

        seed(sourceAccount, 1000);
        pay(customerToken, idempotencyKey, sourceAccount, payload)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.state").value("PENDING"));
        mvc.perform(get("/v1/accounts/" + sourceAccount + "/balance")
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available_balance_minor").value(750));
    }

    @Test
    void staticQrRequiresAnAmountAndUsesTheCustomerAccount() throws Exception {
        JsonNode payer = onboard("qr-static-payer-" + UUID.randomUUID());
        String customerToken = payer.path("access_token").asText();
        UUID sourceAccount = account(payer);
        seed(sourceAccount, 1000);
        UUID destinationAccount = UUID.randomUUID();
        jdbc.update("INSERT INTO ledger_account(id, owner_ref, currency, posted_balance_minor, reserved_balance_minor, participant_id) VALUES (?, 'qr-static-destination', 'USD', 0, 0, 'BANCO_SIERRA')", destinationAccount);
        createdAccounts.add(destinationAccount);

        UUID keyId = UUID.randomUUID();
        String payload = staticPayload(keyId);
        String payloadHash = sha256(payload);
        staticPayloadHashes.add(payloadHash);
        jdbc.update("INSERT INTO public_cholokey_qr_static(payload_hash, key_id) VALUES (?, ?)", payloadHash, keyId);
        when(directory.get(any(UUID.class))).thenReturn(new CholoKeyDirectoryClient.DirectoryEntry(
                keyId, DESTINATION_NETWORK, DESTINATION_PARTICIPANT, "email", "receiver@example.test",
                destinationAccount.toString(), "PERSONAL", "ACTIVE", 1));

        pay(customerToken, "wallet-static-missing-amount", sourceAccount, payload).andExpect(status().isBadRequest());
        mvc.perform(get("/v1/accounts/" + sourceAccount + "/balance").header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available_balance_minor").value(1000));
        mvc.perform(post("/v1/qr/payments")
                        .header("Authorization", "Bearer " + customerToken)
                        .header("Idempotency-Key", "wallet-static-success")
                        .contentType("application/json")
                        .content(mapper.writeValueAsString(Map.of("source_account_id", sourceAccount,
                                "payload", payload, "amount_minor", 300))))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.state").value("PENDING"))
                .andExpect(jsonPath("$.amount_minor").value(300));
        mvc.perform(get("/v1/accounts/" + sourceAccount + "/balance").header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available_balance_minor").value(700));
    }

    @Test
    void customerCannotSpendAnotherCustomersSourceAccount() throws Exception {
        JsonNode owner = onboard("qr-account-owner-" + UUID.randomUUID());
        JsonNode other = onboard("qr-other-customer-" + UUID.randomUUID());
        UUID sourceAccount = account(owner);
        pay(other.path("access_token").asText(), "wallet-qr-cross-customer", sourceAccount, "not-a-qr")
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/accounts/" + sourceAccount + "/balance")
                        .header("Authorization", "Bearer " + owner.path("access_token").asText()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available_balance_minor").value(0));
    }

    @Test
    void rejectsMissingAndAdministrativeAuthentication() throws Exception {
        String body = "{\"source_account_id\":\"00000000-0000-4000-8000-000000000001\",\"payload\":\"not-a-qr\"}";
        mvc.perform(post("/v1/qr/payments").header("Idempotency-Key", "auth-test")
                        .contentType("application/json").content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/v1/qr/payments").header("Authorization", "Bearer test-token")
                        .header("Idempotency-Key", "auth-test")
                        .contentType("application/json").content(body))
                .andExpect(status().isUnauthorized());
    }

    private org.springframework.test.web.servlet.ResultActions pay(String token, String key, UUID sourceAccount, String payload) throws Exception {
        return mvc.perform(post("/v1/qr/payments")
                .header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", key)
                .contentType("application/json")
                .content(mapper.writeValueAsString(Map.of("source_account_id", sourceAccount, "payload", payload))));
    }

    private JsonNode onboard(String reference) throws Exception {
        JsonNode customer = mapper.readTree(mvc.perform(post("/v1/customers").header("Authorization", "Bearer test-token")
                        .contentType("application/json").content("{\"synthetic_reference\":\"" + reference + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        createdCustomers.add(UUID.fromString(customer.path("customer_id").asText()));
        createdAccounts.add(account(customer));
        return customer;
    }

    private UUID account(JsonNode customer) {
        return UUID.fromString(customer.path("accounts").get(0).path("account_id").asText());
    }

    private void seed(UUID account, long amount) {
        jdbc.update("UPDATE ledger_account SET posted_balance_minor = ? WHERE id = ?", amount, account);
    }

    private String dynamicPayload(UUID payloadId, UUID keyId, long amount, String reference, Instant expiresAt) throws Exception {
        Map<String, Object> payload = Map.of("version", "1", "kind", "DYNAMIC", "synthetic", true,
                "payload_id", payloadId, "key_id", keyId, "amount_minor", amount,
                "reference", reference, "expires_at", expiresAt.toString());
        return "cholokey.qr.v1." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(mapper.writeValueAsBytes(payload));
    }

    private String staticPayload(UUID keyId) throws Exception {
        Map<String, Object> payload = Map.of("version", "1", "kind", "STATIC", "synthetic", true,
                "key_id", keyId, "key_type", "email");
        return "cholokey.qr.v1." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(mapper.writeValueAsBytes(payload));
    }

    private String sha256(String value) throws Exception {
        return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }

}
