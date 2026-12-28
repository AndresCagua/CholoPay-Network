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
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Tag("integration")
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {"BANK_API_TOKEN=test-token", "cholopay.participant-id=BANCO_COSTA", "PARTICIPANT_UUID=00000000-0000-4000-8000-000000000101", "cholopay.qr-reservations-enabled=true"})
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
        jdbc.update("DELETE FROM qr_reservation_operation WHERE customer_id IN (" + customerPlaceholders + ")", createdCustomers.toArray());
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
    void customerCanReserveOwnFundsIdempotentlyWithoutDebitingOrPublishing() throws Exception {
        JsonNode alice = onboard("qr-reserve-" + UUID.randomUUID());
        JsonNode bob = onboard("qr-reserve-other-" + UUID.randomUUID());
        String token = alice.path("access_token").asText();
        UUID source = account(alice), transferId = UUID.randomUUID();
        seed(source, 500);
        String body = qrReservationJson(transferId, source, 125, "a".repeat(64));

        JsonNode first = mapper.readTree(mvc.perform(post("/v1/qr/reservations")
                        .header("Authorization", "Bearer " + token).header("Idempotency-Key", "qr-reserve-success")
                        .contentType("application/json").content(body))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString());
        assertEquals(transferId.toString(), first.path("transfer_id").asText());
        assertEquals("ACTIVE", first.path("status").asText());
        assertTrue(!first.path("replayed").asBoolean());
        String reservationId = first.path("reservation_id").asText();

        JsonNode replay = mapper.readTree(mvc.perform(post("/v1/qr/reservations")
                        .header("Authorization", "Bearer " + token).header("Idempotency-Key", "qr-reserve-success")
                        .contentType("application/json").content(body))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString());
        assertEquals(reservationId, replay.path("reservation_id").asText());
        assertTrue(replay.path("replayed").asBoolean());
        mvc.perform(get("/v1/qr/reservations/" + transferId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.transfer_id").value(transferId.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("ACTIVE"));
        mvc.perform(get("/v1/qr/reservations/" + transferId)).andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/qr/reservations/" + transferId)
                        .header("Authorization", "Bearer " + bob.path("access_token").asText()))
                .andExpect(status().isNotFound());

        assertEquals(500, jdbc.queryForObject("SELECT posted_balance_minor FROM ledger_account WHERE id=?", Long.class, source));
        assertEquals(375, balance(source));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM balance_reservation WHERE transfer_id=? AND status='ACTIVE'", Integer.class, transferId));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id=? AND operation_type='RESERVE'", Integer.class, transferId));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE transaction_id=?", Integer.class, transferId));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM inter_network_outbox WHERE aggregate_id=?", Integer.class, transferId));
    }

    @Test
    void rejectsQrReservationWithoutCustomerAuthorizationOrForAnotherCustomersAccount() throws Exception {
        JsonNode alice = onboard("qr-auth-alice-" + UUID.randomUUID());
        JsonNode bob = onboard("qr-auth-bob-" + UUID.randomUUID());
        UUID source = account(alice), transferId = UUID.randomUUID();
        String body = qrReservationJson(transferId, source, 125, "b".repeat(64));
        int reservationsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM balance_reservation", Integer.class);
        long availableBefore = balance(source);
        for (String authorization : new String[]{null, "Basic invalid", "Bearer test-token"}) {
            var request = post("/v1/qr/reservations").header("Idempotency-Key", "qr-reserve-auth")
                    .contentType("application/json").content(body);
            if (authorization != null) request.header("Authorization", authorization);
            mvc.perform(request).andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/v1/qr/reservations").header("Authorization", "Bearer " + bob.path("access_token").asText())
                        .header("Idempotency-Key", "qr-reserve-auth").contentType("application/json").content(body))
                .andExpect(status().isNotFound());
        assertEquals(reservationsBefore, jdbc.queryForObject("SELECT COUNT(*) FROM balance_reservation", Integer.class));
        assertEquals(availableBefore, balance(source));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id=?", Integer.class, transferId));
    }

    @Test
    void rejectsInvalidAndInsufficientQrReservationsWithoutMutation() throws Exception {
        JsonNode alice = onboard("qr-reserve-invalid-" + UUID.randomUUID());
        String token = alice.path("access_token").asText();
        UUID source = account(alice), invalidTransferId = UUID.randomUUID(), insufficientTransferId = UUID.randomUUID();
        seed(source, 500);
        int journalsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM journal", Integer.class);
        int outboxBefore = jdbc.queryForObject("SELECT COUNT(*) FROM inter_network_outbox", Integer.class);
        String invalidBody = qrReservationJson(invalidTransferId, source, 0, "d".repeat(64));
        String insufficientBody = qrReservationJson(insufficientTransferId, source, 501, "e".repeat(64));

        mvc.perform(post("/v1/qr/reservations").header("Authorization", "Bearer " + token)
                        .contentType("application/json").content(qrReservationJson(UUID.randomUUID(), source, 1, "f".repeat(64))))
                .andExpect(status().isBadRequest()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("missing_idempotency_key"));
        mvc.perform(post("/v1/qr/reservations").header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "qr-reserve-invalid-amount").contentType("application/json").content(invalidBody))
                .andExpect(status().isBadRequest()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("invalid_reservation"));
        mvc.perform(post("/v1/qr/reservations").header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "qr-reserve-insufficient").contentType("application/json").content(insufficientBody))
                .andExpect(status().isUnprocessableEntity()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("insufficient_funds"));

        assertEquals(500, jdbc.queryForObject("SELECT posted_balance_minor FROM ledger_account WHERE id=?", Long.class, source));
        assertEquals(500, balance(source));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM balance_reservation WHERE transfer_id IN (?, ?)", Integer.class, invalidTransferId, insufficientTransferId));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id IN (?, ?)", Integer.class, invalidTransferId, insufficientTransferId));
        assertEquals(journalsBefore, jdbc.queryForObject("SELECT COUNT(*) FROM journal", Integer.class));
        assertEquals(outboxBefore, jdbc.queryForObject("SELECT COUNT(*) FROM inter_network_outbox", Integer.class));
    }

    @Test
    void conflictingQrReservationReplayDoesNotChangeReservationOrBalances() throws Exception {
        JsonNode alice = onboard("qr-reserve-conflict-" + UUID.randomUUID());
        String token = alice.path("access_token").asText();
        UUID source = account(alice), transferId = UUID.randomUUID();
        seed(source, 500);
        var base = post("/v1/qr/reservations").header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", "qr-reserve-conflict").contentType("application/json");
        mvc.perform(base.content(qrReservationJson(transferId, source, 125, "c".repeat(64))))
                .andExpect(status().isAccepted());
        mvc.perform(base.content(qrReservationJson(transferId, source, 126, "c".repeat(64))))
                .andExpect(status().isConflict());
        assertEquals(500, jdbc.queryForObject("SELECT posted_balance_minor FROM ledger_account WHERE id=?", Long.class, source));
        assertEquals(375, balance(source));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM balance_reservation WHERE transfer_id=? AND amount_minor=125 AND status='ACTIVE'", Integer.class, transferId));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id=?", Integer.class, transferId));
    }

    @Test
    void customerCanReadOnlyTheirOwnCompletedTransferHistory() throws Exception {
        JsonNode alice = onboard("history-alice-" + UUID.randomUUID());
        JsonNode bob = onboard("history-bob-" + UUID.randomUUID());
        String aliceToken = alice.path("access_token").asText();
        UUID source = account(alice);
        UUID destination = provisionAccount(aliceToken);
        seed(source, 500);
        transfer(aliceToken, source, destination, 125, "history-owned", "USD").andExpect(status().isAccepted());
        int journalsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM journal", Integer.class);
        long sourceBalanceBefore = balance(source);
        long destinationBalanceBefore = balance(destination);

        mvc.perform(get("/v1/accounts/" + source + "/transfers").header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data[0].source_account_id").value(source.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data[0].destination_account_id").value(destination.toString()))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data[0].amount_minor").value(125))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data[0].currency").value("USD"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data[0].state").value("COMPLETED"));
        mvc.perform(get("/v1/accounts/" + source + "/transfers").header("Authorization", "Bearer " + bob.path("access_token").asText()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/v1/accounts/" + source + "/transfers").header("Authorization", "Bearer test-token"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/accounts/" + source + "/transfers")).andExpect(status().isUnauthorized());
        assertEquals(journalsBefore, jdbc.queryForObject("SELECT COUNT(*) FROM journal", Integer.class));
        assertEquals(sourceBalanceBefore, balance(source));
        assertEquals(destinationBalanceBefore, balance(destination));
    }

    @Test
    void transferHistoryPaginatesAndRejectsInvalidCursor() throws Exception {
        JsonNode alice = onboard("history-pages-" + UUID.randomUUID());
        String token = alice.path("access_token").asText();
        UUID source = account(alice), destination = provisionAccount(token);
        seed(source, 1000);
        JsonNode first = mapper.readTree(transfer(token, source, destination, 100, "history-page-1", "USD")
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString());
        transfer(token, source, destination, 100, "history-page-1", "USD").andExpect(status().isAccepted());
        JsonNode second = mapper.readTree(transfer(token, source, destination, 200, "history-page-2", "USD")
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString());

        JsonNode pageOne = mapper.readTree(mvc.perform(get("/v1/accounts/" + source + "/transfers").param("limit", "1")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(second.path("transaction_id").asText(), pageOne.path("data").get(0).path("transaction_id").asText());
        assertEquals("COMPLETED", pageOne.path("data").get(0).path("state").asText());
        assertEquals(source.toString(), pageOne.path("data").get(0).path("source_account_id").asText());
        assertEquals(destination.toString(), pageOne.path("data").get(0).path("destination_account_id").asText());
        assertEquals(200, pageOne.path("data").get(0).path("amount_minor").asLong());
        assertEquals("DEBIT", pageOne.path("data").get(0).path("direction").asText());
        String cursor = pageOne.path("next_cursor").asText();
        if (cursor.isBlank()) throw new AssertionError("first transfer page must return an opaque cursor");
        JsonNode pageTwo = mapper.readTree(mvc.perform(get("/v1/accounts/" + source + "/transfers").param("limit", "1").param("cursor", cursor)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertEquals(first.path("transaction_id").asText(), pageTwo.path("data").get(0).path("transaction_id").asText());
        assertTrue(pageTwo.path("next_cursor").isNull(), "the final transfer page must have a null cursor");
        mvc.perform(get("/v1/accounts/" + destination + "/transfers").param("cursor", cursor)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("invalid_cursor"));
        mvc.perform(get("/v1/accounts/" + source + "/transfers").param("limit", "0")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("invalid_limit"));
        mvc.perform(get("/v1/accounts/" + source + "/transfers").param("limit", "101")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("invalid_limit"));
        mvc.perform(get("/v1/accounts/" + source + "/transfers").param("cursor", "not-a-cursor")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest()).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("invalid_cursor"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE idempotency_key LIKE '%:history-page-1'", Integer.class));
    }

    @Test
    void rejectsInvalidRequestsInsufficientFundsAndConflictingIdempotencyWithoutMutation() throws Exception {
        JsonNode alice = onboard("validation-" + UUID.randomUUID());
        UUID source = account(alice);
        UUID destination = UUID.randomUUID();
        jdbc.update("INSERT INTO ledger_account(id, owner_ref, currency, posted_balance_minor, reserved_balance_minor, participant_id, customer_id) SELECT ?, owner_ref, 'USD', 0, 0, participant_id, customer_id FROM ledger_account WHERE id = ?", destination, source);
        createdAccounts.add(destination);
        seed(source, 500);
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
    private UUID provisionAccount(String token) throws Exception {
        String body = mvc.perform(post("/v1/accounts").header("Authorization", "Bearer " + token))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(mapper.readTree(body).path("account_id").asText());
    }
    private String qrReservationJson(UUID transferId, UUID sourceAccountId, long amount, String fingerprint) throws Exception {
        return mapper.writeValueAsString(Map.of("protocol_version", "p22-qr-v1", "transfer_id", transferId,
                "source_account_id", sourceAccountId, "amount_minor", amount, "currency", "USD",
                "payment_fingerprint", fingerprint));
    }
    private void seed(UUID account, long amount) { jdbc.update("UPDATE ledger_account SET posted_balance_minor = ? WHERE id = ?", amount, account); }
    private long balance(UUID account) { return jdbc.queryForObject("SELECT posted_balance_minor - reserved_balance_minor FROM ledger_account WHERE id = ?", Long.class, account); }
    private org.springframework.test.web.servlet.ResultActions transfer(String token, UUID source, UUID destination, long amount, String key, String currency) throws Exception {
        return mvc.perform(post("/v1/transfers").header("Authorization", "Bearer " + token).header("Idempotency-Key", key)
                .contentType("application/json").content(json(source, destination, amount, currency)));
    }
    private String json(UUID source, UUID destination, long amount, String currency) { return "{\"sourceAccountId\":\"" + source + "\",\"destinationAccountId\":\"" + destination + "\",\"amountMinor\":" + amount + ",\"currency\":\"" + currency + "\",\"correlationId\":\"" + UUID.randomUUID() + "\"}"; }
}
