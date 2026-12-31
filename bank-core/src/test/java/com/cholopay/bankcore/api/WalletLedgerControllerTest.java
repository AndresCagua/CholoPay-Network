package com.cholopay.bankcore.api;

import com.cholopay.bankcore.security.OidcCustomerIdentity;
import com.cholopay.bankcore.service.JdbcPublicLedgerService;
import com.cholopay.bankcore.service.PublicAccountService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WalletLedgerControllerTest {
    @SuppressWarnings("unchecked")
    @Test void allWalletReadsResolveOidcAndUseCustomerScopedServices() throws Exception {
        var provider = mock(ObjectProvider.class);
        var identity = mock(OidcCustomerIdentity.class);
        var accounts = mock(PublicAccountService.class);
        var ledger = mock(JdbcPublicLedgerService.class);
        UUID customer = UUID.randomUUID(), account = UUID.randomUUID();
        when(provider.getIfAvailable()).thenReturn(identity);
        when(identity.resolve("access", "bank-a")).thenReturn(customer);
        when(accounts.balance("bank-a", customer, account)).thenReturn(new PublicAccountService.PublicBalance(account, "USD", 50, 40));
        var page = new PublicAccountService.PublicLedgerPage<PublicAccountService.PublicMovement>(List.of(), null);
        var transferPage = new PublicAccountService.PublicLedgerPage<PublicAccountService.PublicTransfer>(List.of(), null);
        when(ledger.movements("bank-a", customer, account, 25, null)).thenReturn(page);
        when(ledger.journals("bank-a", customer, account, 25, null)).thenReturn(new PublicAccountService.PublicLedgerPage<>(List.of(), "next"));
        when(ledger.transfers("bank-a", customer, account, 25, null)).thenReturn(transferPage);
        var mvc = MockMvcBuilders.standaloneSetup(new WalletLedgerController(provider, accounts, ledger, "bank-a")).build();
        String base = "/v1/wallet/accounts/" + account;
        mvc.perform(get(base + "/balance").header("Authorization", "Bearer access")).andExpect(status().isOk()).andExpect(jsonPath("$.available_balance_minor").value(40));
        mvc.perform(get(base + "/movements").header("Authorization", "Bearer access")).andExpect(status().isOk()).andExpect(jsonPath("$.data").isArray());
        mvc.perform(get(base + "/journals").header("Authorization", "Bearer access")).andExpect(status().isOk()).andExpect(jsonPath("$.next_cursor").value("next"));
        mvc.perform(get(base + "/journals/export").header("Authorization", "Bearer access")).andExpect(status().isOk()).andExpect(header().string("Content-Disposition", "attachment; filename=receiver-journals-page.csv"));
        mvc.perform(get(base + "/transfers").header("Authorization", "Bearer access")).andExpect(status().isOk());
        verify(identity, times(5)).resolve("access", "bank-a");
        verify(accounts).balance("bank-a", customer, account);
        verifyNoMoreInteractions(accounts);
        verify(ledger).movements("bank-a", customer, account, 25, null);
        verify(ledger, times(2)).journals("bank-a", customer, account, 25, null);
        verify(ledger).transfers("bank-a", customer, account, 25, null);
    }

    @SuppressWarnings("unchecked")
    @Test void participantConfigurationMissingIsServiceUnavailable() throws Exception {
        var provider = mock(ObjectProvider.class);
        var accounts = mock(PublicAccountService.class);
        var ledger = mock(JdbcPublicLedgerService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new WalletLedgerController(provider, accounts, ledger, " ")).build();
        mvc.perform(get("/v1/wallet/accounts/" + UUID.randomUUID() + "/balance").header("Authorization", "Bearer access"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("identity_unavailable"));
        verifyNoInteractions(accounts, ledger);
    }

    @SuppressWarnings("unchecked")
    @Test void identityBindingDatabaseFailureReturnsServiceUnavailable() throws Exception {
        var provider = mock(ObjectProvider.class);
        var identity = mock(OidcCustomerIdentity.class);
        var accounts = mock(PublicAccountService.class);
        var ledger = mock(JdbcPublicLedgerService.class);
        when(provider.getIfAvailable()).thenReturn(identity);
        when(identity.resolve("access", "bank-a")).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("database unavailable"));
        var mvc = MockMvcBuilders.standaloneSetup(new WalletLedgerController(provider, accounts, ledger, "bank-a")).build();
        mvc.perform(get("/v1/wallet/accounts/" + UUID.randomUUID() + "/balance").header("Authorization", "Bearer access"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("identity_unavailable"));
        verifyNoInteractions(accounts, ledger);
    }

    @SuppressWarnings("unchecked")
    @Test void rejectsMissingSessionAndInvalidPaginationWithoutLegacyFallback() throws Exception {
        var provider = mock(ObjectProvider.class); var identity = mock(OidcCustomerIdentity.class);
        var accounts = mock(PublicAccountService.class); var ledger = mock(JdbcPublicLedgerService.class);
        when(provider.getIfAvailable()).thenReturn(identity);
        var mvc = MockMvcBuilders.standaloneSetup(new WalletLedgerController(provider, accounts, ledger, "bank-a")).build();
        String base = "/v1/wallet/accounts/" + UUID.randomUUID();
        mvc.perform(get(base + "/balance")).andExpect(status().isUnauthorized());
        mvc.perform(get(base + "/journals").header("Authorization", "Bearer access").param("limit", "101")).andExpect(status().isBadRequest());
        verifyNoInteractions(accounts, ledger);
    }
}
