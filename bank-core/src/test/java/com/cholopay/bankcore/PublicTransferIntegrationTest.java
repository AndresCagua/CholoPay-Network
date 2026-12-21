package com.cholopay.bankcore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Tag("integration")
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {"BANK_API_TOKEN=test-token", "cholopay.participant-id=BANCO_COSTA"})
class PublicTransferIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    private final List<UUID> createdCustomers = new ArrayList<>();
    private final List<UUID> createdAccounts = new ArrayList<>();

    @AfterEach
    void cleanup() {
        if (createdCustomers.isEmpty()) return;
        String customerPlaceholders = String.join(",", java.util.Collections.nCopies(createdCustomers.size(), "?"));
        List<UUID> journalIds = jdbc.query("SELECT DISTINCT journal_id FROM journal_entry WHERE account_id IN (SELECT id FROM ledger_account WHERE customer_id IN (" + customerPlaceholders + "))", (rs, row) -> rs.getObject(1, UUID.class), createdCustomers.toArray());
        jdbc.update("DELETE FROM journal_entry WHERE account_id IN (SELECT id FROM ledger_account WHERE customer_id IN (" + customerPlaceholders + "))", createdCustomers.toArray());
        jdbc.update("DELETE FROM balance_reservation WHERE account_id IN (SELECT id FROM ledger_account WHERE customer_id IN (" + customerPlaceholders + "))", createdCustomers.toArray());
        if (!journalIds.isEmpty()) {
            String journalPlaceholders = String.join(",", java.util.Collections.nCopies(journalIds.size(), "?"));
            jdbc.update("DELETE FROM journal WHERE id IN (" + journalPlaceholders + ")", journalIds.toArray());
        }
        jdbc.update("DELETE FROM ledger_account WHERE customer_id IN (" + customerPlaceholders + ")", createdCustomers.toArray());
        jdbc.update("DELETE FROM public_customer WHERE id IN (" + customerPlaceholders + ")", createdCustomers.toArray());
    }

    @Test
    void transfersOnlyBetweenAccountsOwnedByTheBearerAndReplaysWithoutDuplication() throws Exception {
        JsonNode alice = onboard("alice-" + UUID.randomUUID());
        JsonNode bob = onboard("bob-" + UUID.randomUUID());
        UUID source = account(alice), destination = account(bob);
        seed(source, 500);

        transfer(alice.path("access_token").asText(), source, destination, 125, "public-success", "USD").andExpect(status().isNotFound());
        assertEquals(500, balance(source));
        assertEquals(0, balance(destination));

        UUID ownDestination = UUID.fromString(mapper.readTree(mvc.perform(post("/v1/accounts")
                .header("Authorization", "Bearer " + alice.path("access_token").asText()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("account_id").asText());
        createdAccounts.add(ownDestination);
        transfer(alice.path("access_token").asText(), source, ownDestination, 125, "public-success", "USD").andExpect(status().isAccepted());
        transfer(alice.path("access_token").asText(), source, ownDestination, 125, "public-success", "USD").andExpect(status().isAccepted());
        assertEquals(375, balance(source));
        assertEquals(125, balance(ownDestination));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE idempotency_key LIKE '%:public-success'", Integer.class));
    }

    @Test
    void rejectsInvalidRequestsInsufficientFundsAndConflictingIdempotencyWithoutMutation() throws Exception {
        JsonNode alice = onboard("validation-" + UUID.randomUUID());
        UUID source = account(alice);
        UUID destination = UUID.randomUUID();
        jdbc.update("INSERT INTO ledger_account(id, owner_ref, currency, posted_balance_minor, reserved_balance_minor, participant_id, customer_id) SELECT ?, owner_ref, 'USD', 0, 0, participant_id, customer_id FROM ledger_account WHERE id = ?", destination, source);
        createdAccounts.add(destination);
        String token = alice.path("access_token").asText();
        transfer(token, source, destination, 0, "public-invalid", "USD").andExpect(status().isBadRequest());
        transfer(token, source, destination, 600, "public-funds", "USD").andExpect(status().isUnprocessableEntity());
        transfer(token, source, destination, 100, "public-conflict", "USD").andExpect(status().isAccepted());
        transfer(token, source, destination, 101, "public-conflict", "USD").andExpect(status().isConflict());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE idempotency_key LIKE '%:public-funds'", Integer.class));
        assertEquals(100, balance(destination));
    }

    @Test
    void rejectsMissingAndMalformedAuthorization() throws Exception {
        JsonNode alice = onboard("auth-" + UUID.randomUUID());
        UUID source = account(alice), destination = UUID.randomUUID();
        for (String authorization : new String[]{null, "Basic nope", "Bearer test-token"}) {
            var request = post("/v1/transfers").header("Idempotency-Key", "public-auth").contentType("application/json")
                    .content(json(source, destination, 1, "USD"));
            if (authorization != null) request.header("Authorization", authorization);
            mvc.perform(request).andExpect(status().isUnauthorized());
        }
    }

    private JsonNode onboard(String reference) throws Exception {
        JsonNode customer = mapper.readTree(mvc.perform(post("/v1/customers").header("Authorization", "Bearer test-token")
                .contentType("application/json").content("{\"synthetic_reference\":\"" + reference + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        createdCustomers.add(UUID.fromString(customer.path("customer_id").asText()));
        createdAccounts.add(account(customer));
        return customer;
    }

    private UUID account(JsonNode customer) { return UUID.fromString(customer.path("accounts").get(0).path("account_id").asText()); }
    private void seed(UUID account, long amount) { jdbc.update("UPDATE ledger_account SET posted_balance_minor = ? WHERE id = ?", amount, account); }
    private long balance(UUID account) { return jdbc.queryForObject("SELECT posted_balance_minor - reserved_balance_minor FROM ledger_account WHERE id = ?", Long.class, account); }
    private org.springframework.test.web.servlet.ResultActions transfer(String token, UUID source, UUID destination, long amount, String key, String currency) throws Exception {
        return mvc.perform(post("/v1/transfers").header("Authorization", "Bearer " + token).header("Idempotency-Key", key)
                .contentType("application/json").content(json(source, destination, amount, currency)));
    }
    private String json(UUID source, UUID destination, long amount, String currency) { return "{\"sourceAccountId\":\"" + source + "\",\"destinationAccountId\":\"" + destination + "\",\"amountMinor\":" + amount + ",\"currency\":\"" + currency + "\",\"correlationId\":\"" + UUID.randomUUID() + "\"}"; }
}
