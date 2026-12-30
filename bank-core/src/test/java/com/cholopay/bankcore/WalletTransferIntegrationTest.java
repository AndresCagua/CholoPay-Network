package com.cholopay.bankcore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.cholopay.bankcore.security.OidcCustomerIdentity;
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

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Tag("integration")
@SpringBootTest @AutoConfigureMockMvc
@TestPropertySource(properties = {"BANK_API_TOKEN=test-token", "cholopay.participant-id=BANCO_COSTA", "PARTICIPANT_UUID=00000000-0000-4000-8000-000000000101", "cholopay.qr-reservations-enabled=true"})
class WalletTransferIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @MockBean OidcCustomerIdentity identity;
    private final List<UUID> customers = new ArrayList<>();

    @AfterEach void cleanup() {
        if (customers.isEmpty()) return;
        String marks = String.join(",", java.util.Collections.nCopies(customers.size(), "?"));
        List<UUID> journals = jdbc.query("SELECT DISTINCT journal_id FROM journal_entry WHERE account_id IN (SELECT id FROM ledger_account WHERE customer_id IN (" + marks + "))", (rs, row) -> rs.getObject(1, UUID.class), customers.toArray());
        jdbc.update("DELETE FROM journal_entry WHERE account_id IN (SELECT id FROM ledger_account WHERE customer_id IN (" + marks + "))", customers.toArray());
        jdbc.update("DELETE FROM balance_reservation WHERE account_id IN (SELECT id FROM ledger_account WHERE customer_id IN (" + marks + "))", customers.toArray());
        if (!journals.isEmpty()) { String jm = String.join(",", java.util.Collections.nCopies(journals.size(), "?")); jdbc.update("DELETE FROM journal WHERE id IN (" + jm + ")", journals.toArray()); }
        jdbc.update("DELETE FROM ledger_account WHERE customer_id IN (" + marks + ")", customers.toArray());
        jdbc.update("DELETE FROM public_customer WHERE id IN (" + marks + ")", customers.toArray());
    }

    @Test void oidcTransferRequiresBothAccountsAndReplaysLegacyIdempotencyNamespace() throws Exception {
        JsonNode customer = onboard("wallet-transfer-" + UUID.randomUUID());
        String token = customer.path("access_token").asText();
        JsonNode other = onboard("wallet-other-" + UUID.randomUUID());
        String oidc = "verified-wallet-customer";
        when(identity.resolve(oidc, "BANCO_COSTA")).thenReturn(UUID.fromString(customer.path("customer_id").asText()));
        UUID source = account(customer), ownDestination = provision(token), otherAccount = account(other);
        jdbc.update("UPDATE ledger_account SET posted_balance_minor=1000 WHERE id=?", source);
        int journals = jdbc.queryForObject("SELECT COUNT(*) FROM journal", Integer.class);
        transfer(oidc, source, otherAccount, "wallet-owned-denied").andExpect(status().isNotFound());
        assertEquals(journals, jdbc.queryForObject("SELECT COUNT(*) FROM journal", Integer.class));
        assertEquals(1000, balance(source));
        legacyTransfer(token, source, ownDestination, "wallet-same-key").andExpect(status().isAccepted());
        transfer(oidc, source, ownDestination, "wallet-same-key").andExpect(status().isAccepted());
        assertEquals(875, balance(source));
        assertEquals(125, balance(ownDestination));
        String oidcFirstKey = "wallet-oidc-first";
        transfer(oidc, source, ownDestination, oidcFirstKey).andExpect(status().isAccepted());
        legacyTransfer(token, source, ownDestination, oidcFirstKey).andExpect(status().isAccepted());
        assertEquals(750, balance(source));
        assertEquals(250, balance(ownDestination));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE idempotency_key LIKE '%:wallet-same-key'", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE idempotency_key LIKE '%:wallet-oidc-first'", Integer.class));
    }

    private JsonNode onboard(String ref) throws Exception {
        JsonNode value = mapper.readTree(mvc.perform(post("/v1/customers").header("Authorization", "Bearer test-token").contentType("application/json").content("{\"synthetic_reference\":\"" + ref + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString());
        customers.add(UUID.fromString(value.path("customer_id").asText())); return value;
    }
    private UUID account(JsonNode customer) { return UUID.fromString(customer.path("accounts").get(0).path("account_id").asText()); }
    private UUID provision(String token) throws Exception { return UUID.fromString(mapper.readTree(mvc.perform(post("/v1/accounts").header("Authorization", "Bearer " + token)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).path("account_id").asText()); }
    private long balance(UUID id) { return jdbc.queryForObject("SELECT posted_balance_minor-reserved_balance_minor FROM ledger_account WHERE id=?", Long.class, id); }
    private org.springframework.test.web.servlet.ResultActions transfer(String token, UUID source, UUID destination, String key) throws Exception {
        return transferTo("/v1/wallet/transfers", token, source, destination, key);
    }
    private org.springframework.test.web.servlet.ResultActions legacyTransfer(String token, UUID source, UUID destination, String key) throws Exception {
        return transferTo("/v1/transfers", token, source, destination, key);
    }
    private org.springframework.test.web.servlet.ResultActions transferTo(String path, String token, UUID source, UUID destination, String key) throws Exception {
        String json = "{\"source_account_id\":\"" + source + "\",\"destination_account_id\":\"" + destination + "\",\"amount_minor\":125,\"currency\":\"USD\"}";
        return mvc.perform(post(path).header("Authorization", "Bearer " + token).header("Idempotency-Key", key).contentType("application/json").content(json));
    }
}
