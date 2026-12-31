package com.cholopay.bankcore.api;

import com.cholopay.bankcore.service.CustomerIdentityBindingService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CustomerIdentityBindingControllerTest {
    @Test
    void bindingRequiresBankAdministratorAndDoesNotAcceptCustomerCredentials() throws Exception {
        var service = mock(CustomerIdentityBindingService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new CustomerIdentityBindingController(service, "bank-a", "admin-token")).build();
        String body = "{\"issuer\":\"https://issuer.example.test\",\"subject\":\"alice\",\"customer_id\":\"" + UUID.randomUUID() + "\"}";
        mvc.perform(post("/internal/v1/customer-identity-bindings").contentType("application/json").content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/v1/customer-identity-bindings").header("Authorization", "Bearer customer-token")
                .contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test
    void authorizedBindingUsesConfiguredBankParticipant() throws Exception {
        var service = mock(CustomerIdentityBindingService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new CustomerIdentityBindingController(service, "bank-a", "admin-token")).build();
        UUID customer = UUID.randomUUID();
        String body = "{\"issuer\":\"https://issuer.example.test\",\"subject\":\"alice\",\"customer_id\":\"" + customer + "\"}";
        mvc.perform(post("/internal/v1/customer-identity-bindings").header("Authorization", "Bearer admin-token")
                .contentType("application/json").content(body)).andExpect(status().isCreated());
        verify(service).bind("bank-a", "https://issuer.example.test", "alice", customer);
    }
}
