package com.cholopay.bankcore.api;

import com.cholopay.bankcore.security.OidcCustomerIdentity;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class WalletSessionControllerTest {
    @SuppressWarnings("unchecked")
    @Test void returnsStableOpaqueSessionAndNoStoreForAuthenticatedBinding() throws Exception {
        var provider = mock(ObjectProvider.class); var identity = mock(OidcCustomerIdentity.class);
        when(provider.getIfAvailable()).thenReturn(identity);
        when(identity.sessionId("rotated-token", "bank-a")).thenReturn("opaque-session");
        var mvc = MockMvcBuilders.standaloneSetup(new WalletSessionController(provider, "bank-a")).build();
        mvc.perform(get("/v1/wallet/session").header("Authorization", "Bearer rotated-token"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(content().json("{\"session_id\":\"opaque-session\"}"));
    }

    @SuppressWarnings("unchecked")
    @Test void rejectsMissingOrUnboundIdentityWithoutSessionValueAndReportsUnavailableConfiguration() throws Exception {
        var provider = mock(ObjectProvider.class); var identity = mock(OidcCustomerIdentity.class);
        when(provider.getIfAvailable()).thenReturn(identity);
        when(identity.sessionId("bad", "bank-a")).thenThrow(new SecurityException());
        var mvc = MockMvcBuilders.standaloneSetup(new WalletSessionController(provider, "bank-a")).build();
        mvc.perform(get("/v1/wallet/session")).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.session_id").doesNotExist());
        mvc.perform(get("/v1/wallet/session").header("Authorization", "Bearer bad"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.session_id").doesNotExist());
        when(provider.getIfAvailable()).thenReturn(null);
        var unavailable = MockMvcBuilders.standaloneSetup(new WalletSessionController(provider, "bank-a")).build();
        unavailable.perform(get("/v1/wallet/session").header("Authorization", "Bearer good")).andExpect(status().isServiceUnavailable());
    }
}
