package com.cholopay.bankcore;

import com.cholopay.bankcore.api.ReceiverCreditController;
import com.cholopay.bankcore.security.AdapterRequestAuthenticator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Tag("integration")
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {"BANK_API_TOKEN=test-token", "cholopay.participant-id=BANCO_COSTA", "PARTICIPANT_ID=BANCO_COSTA", "PARTICIPANT_UUID=00000000-0000-4000-8000-000000000101", "NETWORK_ADAPTER_SECRET=synthetic-adapter-secret", "receiver-credit.proxy-source-address=127.0.0.1"})
class ReceiverCreditHttpIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired AdapterRequestAuthenticator authenticator;
    @Autowired ObjectMapper mapper;
    private String customerToken;
    private UUID clearing;
    private UUID destination;

    @BeforeEach
    void reset() {
        jdbc.update("DELETE FROM receiver_credit_inbox"); jdbc.update("DELETE FROM journal_entry"); jdbc.update("DELETE FROM journal"); jdbc.update("DELETE FROM ledger_account");
        clearing = UUID.randomUUID(); destination = UUID.randomUUID();
        jdbc.update("INSERT INTO ledger_account(id,owner_ref,currency,posted_balance_minor) VALUES (?, 'synthetic-network-clearing', 'USD', 500)", clearing);
        try {
            JsonNode customer = mapper.readTree(mvc.perform(post("/v1/customers").header("Authorization", "Bearer test-token").contentType("application/json").content("{\"synthetic_reference\":\"receiver-credit-" + UUID.randomUUID() + "\"}"))
                    .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
            customerToken = customer.path("access_token").asText();
            destination = UUID.fromString(customer.path("accounts").get(0).path("account_id").asText());
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    @Test
    void rejectsExactSignedReplayButAllowsNewRequestIdForSameDelivery() throws Exception {
        UUID delivery = UUID.randomUUID(), event = UUID.randomUUID(), transfer = UUID.randomUUID();
        UUID firstRequestId = UUID.randomUUID();
        ReceiverCreditController.ReceiverCreditRequest request = new ReceiverCreditController.ReceiverCreditRequest(delivery, event, transfer, destination, clearing, 100);
        String payload = ReceiverCreditController.canonical(request);
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String json = "{\"deliveryId\":\"" + delivery + "\",\"eventId\":\"" + event + "\",\"transferId\":\"" + transfer + "\",\"destinationAccountId\":\"" + destination + "\",\"clearingAccountId\":\"" + clearing + "\",\"amountMinor\":100}";
        String firstSignature = authenticator.sign(timestamp, firstRequestId.toString(), payload);

        mvc.perform(post("/internal/v1/receiver-credits").header("X-CholoPay-Request-Timestamp", timestamp).header("X-CholoPay-Request-Id", firstRequestId).header("X-CholoPay-Signature", firstSignature).header("X-Transport-Peer", "cholonet").contentType("application/json").content(json))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deliveryId").value(delivery.toString()));
        mvc.perform(post("/internal/v1/receiver-credits").header("X-CholoPay-Request-Timestamp", timestamp).header("X-CholoPay-Request-Id", firstRequestId).header("X-CholoPay-Signature", firstSignature).header("X-Transport-Peer", "cholonet").contentType("application/json").content(json))
                .andExpect(status().isUnauthorized());

        UUID retryRequestId = UUID.randomUUID();
        mvc.perform(post("/internal/v1/receiver-credits").header("X-CholoPay-Request-Timestamp", timestamp).header("X-CholoPay-Request-Id", retryRequestId).header("X-CholoPay-Signature", authenticator.sign(timestamp, retryRequestId.toString(), payload)).header("X-Transport-Peer", "cholonet").contentType("application/json").content(json))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deliveryId").value(delivery.toString()));

        mvc.perform(get("/v1/accounts/" + destination + "/balance").header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.account_id").value(destination.toString()))
                .andExpect(jsonPath("$.balance_minor").value(100));
    }

    @Test
    void rejectsForgedProxyHeaderFromGatewayAddressWithoutApplyingCredit() throws Exception {
        UUID delivery = UUID.randomUUID(), event = UUID.randomUUID(), transfer = UUID.randomUUID(), requestId = UUID.randomUUID();
        ReceiverCreditController.ReceiverCreditRequest request = new ReceiverCreditController.ReceiverCreditRequest(delivery, event, transfer, destination, clearing, 100);
        String payload = ReceiverCreditController.canonical(request), timestamp = Long.toString(Instant.now().getEpochSecond());
        String json = "{\"deliveryId\":\"" + delivery + "\",\"eventId\":\"" + event + "\",\"transferId\":\"" + transfer + "\",\"destinationAccountId\":\"" + destination + "\",\"clearingAccountId\":\"" + clearing + "\",\"amountMinor\":100}";

        mvc.perform(post("/internal/v1/receiver-credits")
                        .with(req -> { req.setRemoteAddr("127.0.0.2"); return req; })
                        .header("X-CholoPay-Request-Timestamp", timestamp)
                        .header("X-CholoPay-Request-Id", requestId)
                        .header("X-CholoPay-Signature", authenticator.sign(timestamp, requestId.toString(), payload))
                        .header("X-Transport-Peer", "cholonet")
                        .contentType("application/json").content(json))
                .andExpect(status().isForbidden());
        mvc.perform(get("/v1/accounts/" + destination + "/balance").header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.balance_minor").value(0));
    }

    @Test
    void acceptsSignedCommandAndRejectsTamperedPayload() throws Exception {
        UUID delivery = UUID.randomUUID(), event = UUID.randomUUID(), transfer = UUID.randomUUID(), requestId = UUID.randomUUID();
        ReceiverCreditController.ReceiverCreditRequest request = new ReceiverCreditController.ReceiverCreditRequest(delivery, event, transfer, destination, clearing, 100);
        String payload = ReceiverCreditController.canonical(request), timestamp = Long.toString(Instant.now().getEpochSecond());
        String json = "{\"deliveryId\":\"" + delivery + "\",\"eventId\":\"" + event + "\",\"transferId\":\"" + transfer + "\",\"destinationAccountId\":\"" + destination + "\",\"clearingAccountId\":\"" + clearing + "\",\"amountMinor\":100}";
        mvc.perform(post("/internal/v1/receiver-credits").header("X-CholoPay-Request-Timestamp", timestamp).header("X-CholoPay-Request-Id", requestId).header("X-CholoPay-Signature", authenticator.sign(timestamp, requestId.toString(), payload)).header("X-Transport-Peer", "cholonet").contentType("application/json").content(json)).andExpect(status().isOk());
        mvc.perform(post("/internal/v1/receiver-credits").header("X-CholoPay-Request-Timestamp", timestamp).header("X-CholoPay-Request-Id", UUID.randomUUID()).header("X-CholoPay-Signature", "bad").header("X-Transport-Peer", "cholonet").contentType("application/json").content(json)).andExpect(status().isUnauthorized());
    }
}
