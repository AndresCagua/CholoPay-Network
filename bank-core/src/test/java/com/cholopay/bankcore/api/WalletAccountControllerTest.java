package com.cholopay.bankcore.api;

import com.cholopay.bankcore.security.OidcCustomerIdentity;
import com.cholopay.bankcore.service.WalletAccountService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WalletAccountControllerTest {
    @SuppressWarnings("unchecked")
    @Test
    void sessionRequiredAndAccountsUseTheResolvedCustomer() throws Exception {
        var provider = mock(ObjectProvider.class);
        var identity = mock(OidcCustomerIdentity.class);
        var accounts = mock(WalletAccountService.class);
        when(provider.getIfAvailable()).thenReturn(identity);
        UUID customer = UUID.randomUUID();
        when(identity.resolve("verified-token", "bank-a")).thenReturn(customer);
        when(accounts.accounts("bank-a", customer)).thenReturn(List.of());
        var mvc = MockMvcBuilders.standaloneSetup(new WalletAccountController(provider, accounts, "bank-a")).build();
        mvc.perform(get("/v1/wallet/accounts")).andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/wallet/accounts").header("Authorization", "Bearer verified-token"))
                .andExpect(status().isOk());
        verify(accounts).accounts("bank-a", customer);
        verifyNoMoreInteractions(accounts);
    }

    @SuppressWarnings("unchecked")
    @Test
    void acceptsCaseInsensitiveBearerScheme() throws Exception {
        var provider = mock(ObjectProvider.class);
        var identity = mock(OidcCustomerIdentity.class);
        var accounts = mock(WalletAccountService.class);
        when(provider.getIfAvailable()).thenReturn(identity);
        UUID customer = UUID.randomUUID();
        when(identity.resolve("verified-token", "bank-a")).thenReturn(customer);
        when(accounts.accounts("bank-a", customer)).thenReturn(List.of());
        var mvc = MockMvcBuilders.standaloneSetup(new WalletAccountController(provider, accounts, "bank-a")).build();
        mvc.perform(get("/v1/wallet/accounts").header("Authorization", "bearer verified-token"))
                .andExpect(status().isOk());
        verify(identity).resolve("verified-token", "bank-a");
    }

    @SuppressWarnings("unchecked")
    @Test
    void unavailableIdentityConfigurationFailsClosed() throws Exception {
        var provider = mock(ObjectProvider.class);
        var accounts = mock(WalletAccountService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new WalletAccountController(provider, accounts, "bank-a")).build();
        mvc.perform(get("/v1/wallet/accounts").header("Authorization", "Bearer token"))
                .andExpect(status().isServiceUnavailable());
        verifyNoInteractions(accounts);
    }
}
