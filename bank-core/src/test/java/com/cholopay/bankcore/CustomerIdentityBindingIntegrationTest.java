package com.cholopay.bankcore;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Tag("integration")
@SpringBootTest
@AutoConfigureMockMvc(print = org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint.NONE, printOnlyOnFailure = false)
@TestPropertySource(properties = {"BANK_API_TOKEN=identity-test-admin", "cholopay.participant-id=IDENTITY_TEST"})
class CustomerIdentityBindingIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    @Test
    void onlyBankAdministratorCanBindAnExistingCustomerOnce() throws Exception {
        String reference = "identity-test-" + UUID.randomUUID();
        String created = mvc.perform(post("/v1/customers").header("Authorization", "Bearer identity-test-admin")
                .contentType("application/json").content("{\"synthetic_reference\":\"" + reference + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        var customer = mapper.readTree(created);
        String customerId = customer.path("customer_id").asText();
        String subject = "subject-" + UUID.randomUUID();
        String body = "{\"issuer\":\"https://issuer.example.test\",\"subject\":\"" + subject
                + "\",\"customer_id\":\"" + customerId + "\"}";
        mvc.perform(post("/internal/v1/customer-identity-bindings")
                .header("Authorization", "Bearer " + customer.path("access_token").asText())
                .contentType("application/json").content(body)).andExpect(status().isUnauthorized());
        String unknown = body.replace(customerId, UUID.randomUUID().toString());
        mvc.perform(post("/internal/v1/customer-identity-bindings").header("Authorization", "Bearer identity-test-admin")
                .contentType("application/json").content(unknown)).andExpect(status().isUnprocessableEntity());
        mvc.perform(post("/internal/v1/customer-identity-bindings").header("Authorization", "Bearer identity-test-admin")
                .contentType("application/json").content(body)).andExpect(status().isCreated());
        mvc.perform(post("/internal/v1/customer-identity-bindings").header("Authorization", "Bearer identity-test-admin")
                .contentType("application/json").content(body)).andExpect(status().isConflict());
    }
}
