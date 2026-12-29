package com.cholopay.bankcore.api;

import com.cholopay.bankcore.security.OidcCustomerIdentity;
import com.cholopay.bankcore.service.CholoKeyService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class WalletQrPaymentControllerTest {
    @SuppressWarnings("unchecked")
    @Test
    void acceptsCaseInsensitiveBearerScheme() throws Exception {
        var provider = mock(ObjectProvider.class);
        var identity = mock(OidcCustomerIdentity.class);
        var payments = mock(CholoKeyService.class);
        when(provider.getIfAvailable()).thenReturn(identity);
        UUID customer = UUID.randomUUID();
        when(identity.resolve("verified-token", "bank-a")).thenReturn(customer);
        when(payments.payQrForCustomer(anyString(), any(), any(), eq(customer), any(), anyString(), any(), anyString()))
                .thenReturn(new CholoKeyService.PaymentResult(UUID.randomUUID(), UUID.randomUUID(), null, "COMPLETED", 100, "USD", null));
        var mvc = MockMvcBuilders.standaloneSetup(new WalletQrPaymentController(provider, payments, "bank-a",
                "00000000-0000-4000-8000-000000000011", "00000000-0000-4000-8000-000000000021")).build();
        mvc.perform(post("/v1/wallet/qr/payments").header("Authorization", "bearer verified-token")
                .header("Idempotency-Key", "same-attempt").contentType("application/json")
                .content("{\"source_account_id\":\"00000000-0000-4000-8000-000000000032\",\"payload\":\"test\",\"amount_minor\":100}"))
                .andExpect(status().isOk());
        verify(identity).resolve("verified-token", "bank-a");
    }
}
