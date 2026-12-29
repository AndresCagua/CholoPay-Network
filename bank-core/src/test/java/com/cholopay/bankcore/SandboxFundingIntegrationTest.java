package com.cholopay.bankcore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.cholopay.bankcore.service.JdbcPublicAccountService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Tag("integration")
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@TestPropertySource(properties = {
        "cholopay.sandbox-funding.enabled=true",
        "cholopay.sandbox-funding.operator-token=test-sandbox-operator-token",
        "cholopay.participant-id=BANCO_COSTA"
})
class SandboxFundingIntegrationTest {
    private static final String OPERATOR = "Bearer test-sandbox-operator-token";
    private static final UUID FUNDING_ACCOUNT = UUID.fromString("00000000-0000-4000-8000-000000000025");

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;
    private UUID accountId;

    @BeforeEach
    void createCustomerAccount() {
        UUID customerId = UUID.randomUUID();
        accountId = UUID.randomUUID();
        jdbc.update("INSERT INTO public_customer(id, participant_id, synthetic_reference, api_token_hash) VALUES (?, 'BANCO_COSTA', ?, ?)",
                customerId, "sandbox-funding-test-" + customerId,
                JdbcPublicAccountService.hashToken(UUID.randomUUID().toString()));
        jdbc.update("INSERT INTO ledger_account(id, owner_ref, currency, posted_balance_minor, reserved_balance_minor, participant_id, customer_id) VALUES (?, ?, 'USD', 0, 0, 'BANCO_COSTA', ?)",
                accountId, "customer:" + customerId, customerId);
    }

    @Test
    void creditsCustomerWithBalancedJournalAndReplaysExactlyOnce() throws Exception {
        String key = "sandbox-fund-" + UUID.randomUUID();
        long poolBefore = balance(FUNDING_ACCOUNT);
        MvcResult firstResult = fund(key, 1_000)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.state").value("APPLIED"))
                .andExpect(jsonPath("$.replayed").value(false))
                .andReturn();
        JsonNode first = objectMapper.readTree(firstResult.getResponse().getContentAsString());

        assertEquals(1_000, balance(accountId));
        assertEquals(poolBefore - 1_000, balance(FUNDING_ACCOUNT));
        assertEquals(0, jdbc.queryForObject("""
                SELECT COALESCE(SUM(CASE WHEN direction = 'CREDIT' THEN amount_minor ELSE -amount_minor END), 0)
                FROM journal_entry WHERE journal_id = ?
                """, Long.class, UUID.fromString(first.path("journal_id").asText())));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM journal_entry WHERE journal_id = ?",
                Integer.class, UUID.fromString(first.path("journal_id").asText())));

        MvcResult replayResult = fund(key, 1_000).andReturn();
        JsonNode replay = objectMapper.readTree(replayResult.getResponse().getContentAsString());
        assertEquals(200, replayResult.getResponse().getStatus());
        assertEquals(first.path("transaction_id"), replay.path("transaction_id"));
        assertEquals(first.path("journal_id"), replay.path("journal_id"));
        assertEquals(1_000, balance(accountId));
        assertEquals(poolBefore - 1_000, balance(FUNDING_ACCOUNT));
        assertEquals(1, journalCountForAccount());
    }

    @Test
    void rejectsMissingOrInvalidOperatorAuthorizationWithoutChangingBalances() throws Exception {
        long poolBefore = balance(FUNDING_ACCOUNT);
        mvc.perform(post("/internal/v1/sandbox/funding")
                        .header("Idempotency-Key", "unauthorized-" + UUID.randomUUID())
                        .contentType("application/json")
                        .content(requestBody(1_000)))
                .andExpect(status().isUnauthorized());
        assertEquals(0, balance(accountId));
        assertEquals(poolBefore, balance(FUNDING_ACCOUNT));
        assertEquals(0, journalCountForAccount());
    }

    @Test
    void rejectsChangedPayloadForAnExistingIdempotencyKey() throws Exception {
        String key = "sandbox-conflict-" + UUID.randomUUID();
        fund(key, 1_000).andExpect(status().isCreated());
        long poolAfterFirst = balance(FUNDING_ACCOUNT);

        mvc.perform(post("/internal/v1/sandbox/funding")
                        .header("Authorization", OPERATOR)
                        .header("Idempotency-Key", key)
                        .contentType("application/json")
                        .content(requestBody(2_000)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("idempotency_conflict"));

        assertEquals(1_000, balance(accountId));
        assertEquals(poolAfterFirst, balance(FUNDING_ACCOUNT));
        assertEquals(1, journalCountForAccount());
    }

    @Test
    void rejectsForeignAccountsExcessiveAmountsAndInsufficientPool() throws Exception {
        UUID foreignAccount = UUID.randomUUID();
        UUID foreignCustomer = UUID.randomUUID();
        jdbc.update("INSERT INTO public_customer(id, participant_id, synthetic_reference, api_token_hash) VALUES (?, 'BANCO_SIERRA', ?, ?)",
                foreignCustomer, "sandbox-foreign-" + foreignCustomer,
                JdbcPublicAccountService.hashToken(UUID.randomUUID().toString()));
        jdbc.update("INSERT INTO ledger_account(id, owner_ref, currency, participant_id, customer_id) VALUES (?, 'foreign-customer', 'USD', 'BANCO_SIERRA', ?)",
                foreignAccount, foreignCustomer);

        mvc.perform(post("/internal/v1/sandbox/funding")
                        .header("Authorization", OPERATOR).header("Idempotency-Key", "foreign-" + UUID.randomUUID())
                        .contentType("application/json")
                        .content("{\"account_id\":\"" + foreignAccount + "\",\"amount_minor\":1000}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/internal/v1/sandbox/funding")
                        .header("Authorization", OPERATOR).header("Idempotency-Key", "limit-" + UUID.randomUUID())
                        .contentType("application/json").content(requestBody(100_001)))
                .andExpect(status().isBadRequest());

        jdbc.update("UPDATE ledger_account SET posted_balance_minor = 0 WHERE id = ?", FUNDING_ACCOUNT);
        mvc.perform(post("/internal/v1/sandbox/funding")
                        .header("Authorization", OPERATOR).header("Idempotency-Key", "empty-" + UUID.randomUUID())
                        .contentType("application/json").content(requestBody(1_000)))
                .andExpect(status().isUnprocessableEntity());
        assertEquals(0, balance(accountId));
        assertEquals(0, balance(FUNDING_ACCOUNT));
        assertEquals(0, journalCountForAccount());
    }

    private org.springframework.test.web.servlet.ResultActions fund(String key, long amount) throws Exception {
        return mvc.perform(post("/internal/v1/sandbox/funding")
                .header("Authorization", OPERATOR)
                .header("Idempotency-Key", key)
                .contentType("application/json")
                .content(requestBody(amount)));
    }


    private String requestBody(long amount) {
        return "{\"account_id\":\"" + accountId + "\",\"amount_minor\":" + amount + "}";
    }

    private long balance(UUID id) {
        return jdbc.queryForObject("SELECT posted_balance_minor - reserved_balance_minor FROM ledger_account WHERE id = ?", Long.class, id);
    }

    private int journalCountForAccount() {
        return jdbc.queryForObject("SELECT COUNT(DISTINCT journal_id) FROM journal_entry WHERE account_id = ?",
                Integer.class, accountId);
    }
}