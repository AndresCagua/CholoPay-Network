package com.cholopay.bankcore;

import com.cholopay.bankcore.api.PublicAccountController;
import com.cholopay.bankcore.service.PublicAccountService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PublicAccountControllerTest {
    private final UUID own = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final com.cholopay.bankcore.service.JdbcPublicLedgerService ledger = mock(com.cholopay.bankcore.service.JdbcPublicLedgerService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new PublicAccountController(new FakeService(), ledger, "BANCO_SIERRA", "bank-token")).build();

    @Test
    void journalExportIsABoundedCsvPageAndKeepsCustomerAuthorization() throws Exception {
        UUID journalId = UUID.randomUUID();
        var page = new PublicAccountService.PublicLedgerPage<>(List.of(
                new PublicAccountService.PublicJournal(journalId, UUID.randomUUID(), "idem,1", UUID.randomUUID(),
                        List.of(new PublicAccountService.PublicJournalEntry(own, 125, "CREDIT", "USD")), Instant.parse("2025-01-01T00:00:00Z"))), "next");
        when(ledger.journals("BANCO_SIERRA", "customer-token", own, 1, null)).thenReturn(page);

        mvc.perform(get("/v1/accounts/" + own + "/journals/export").param("limit", "1")
                        .header("Authorization", "Bearer customer-token"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Content-Type", "text/csv"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().string(org.hamcrest.Matchers.containsString("journal_id,transaction_id")))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().string(org.hamcrest.Matchers.containsString("\"idem,1\"")));

        mvc.perform(get("/v1/accounts/" + own + "/journals/export").header("Authorization", "Bearer bank-token"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void onboardingRequiresBankAuthorizationAndReturnsSyntheticCustomerToken() throws Exception {
        mvc.perform(post("/v1/customers").contentType("application/json").content("{\"synthetic_reference\":\"customer-001\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/v1/customers").header("Authorization", "Bearer bank-token")
                        .contentType("application/json").content("{\"synthetic_reference\":\"customer-001\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.access_token").value("customer-token"))
                .andExpect(jsonPath("$.accounts[0].account_id").value(own.toString()));
    }

    @Test
    void customerCanProvisionAdditionalOwnedUsdAccount() throws Exception {
        mvc.perform(post("/v1/accounts").header("Authorization", "Bearer customer-token"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.currency").value("USD"));
        mvc.perform(post("/v1/accounts").header("Authorization", "Bearer bank-token"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void listingAndBalanceUseCustomerTokenAndDoNotCrossAccount() throws Exception {
        mvc.perform(get("/v1/accounts")).andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/accounts").header("Authorization", "Bearer customer-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accounts[0].account_id").value(own.toString()));
        mvc.perform(get("/v1/accounts/" + own + "/balance").header("Authorization", "Bearer customer-token"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.account_id").value(own.toString()));
        mvc.perform(get("/v1/accounts/" + other + "/balance").header("Authorization", "Bearer customer-token"))
                .andExpect(status().isNotFound());
    }

    private class FakeService implements PublicAccountService {
        public OnboardedCustomer onboard(String participantId, String reference) {
            return new OnboardedCustomer(UUID.randomUUID(), reference, "customer-token", List.of(new PublicAccount(own, "USD", 1000, 900)));
        }
        public PublicAccount provisionAccount(String participantId, String token) {
            if (!"customer-token".equals(token)) throw new SecurityException();
            return new PublicAccount(UUID.randomUUID(), "USD", 0, 0);
        }
        public List<PublicAccount> accounts(String participantId, String token) {
            if (!"customer-token".equals(token)) throw new SecurityException();
            return List.of(new PublicAccount(own, "USD", 1000, 900));
        }
        public PublicBalance balance(String participantId, String token, UUID accountId) {
            if (!"customer-token".equals(token)) throw new SecurityException();
            return own.equals(accountId) ? new PublicBalance(own, "USD", 1000, 900) : null;
        }
    }
}
