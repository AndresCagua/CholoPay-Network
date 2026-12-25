package com.cholopay.bankcore.api;

import com.cholopay.bankcore.security.AdapterRequestAuthenticator;
import com.cholopay.bankcore.service.InterNetworkTransferService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InterNetworkTransferControllerTest {
    @Test
    void rejectsUnsignedInternalOrderWithoutCallingService() throws Exception {
        var service = mock(InterNetworkTransferService.class);
        var authenticator = mock(AdapterRequestAuthenticator.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new InterNetworkTransferController(service, authenticator)).build();
        mvc.perform(post("/internal/v1/inter-network/transfers")
                .header("Idempotency-Key", "test-key")
                .contentType("application/json")
                .content("{\"amountMinor\":125,\"currency\":\"USD\"}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
    }

    @Test
    void acceptsSignedOrderAndRejectsTamperedOrder() throws Exception {
        var service = mock(InterNetworkTransferService.class);
        var authenticator = new AdapterRequestAuthenticator("synthetic-secret");
        var request = new InterNetworkTransferController.Request(null, null, null, null, null, null,
                125, "USD", null, null, "trace", null);
        String timestamp = Long.toString(java.time.Instant.now().getEpochSecond());
        String requestId = java.util.UUID.randomUUID().toString();
        String signature = authenticator.sign(timestamp, requestId, InterNetworkTransferController.canonicalOrder(request, "test-key"));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new InterNetworkTransferController(service, authenticator)).build();
        var signed = post("/internal/v1/inter-network/transfers").header("Idempotency-Key", "test-key")
                .header("X-CholoPay-Request-Timestamp", timestamp).header("X-CholoPay-Request-Id", requestId)
                .header("X-CholoPay-Signature", signature).contentType("application/json");
        mvc.perform(signed.content("{\"amountMinor\":126,\"currency\":\"USD\",\"traceId\":\"trace\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/v1/inter-network/transfers").header("Idempotency-Key", "test-key")
                .header("X-CholoPay-Request-Timestamp", Long.toString(java.time.Instant.now().getEpochSecond() - 301))
                .header("X-CholoPay-Request-Id", requestId).header("X-CholoPay-Signature", signature)
                .contentType("application/json").content("{\"amountMinor\":125,\"currency\":\"USD\",\"traceId\":\"trace\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/internal/v1/inter-network/transfers").header("Idempotency-Key", "test-key")
                .header("X-CholoPay-Request-Timestamp", timestamp).header("X-CholoPay-Request-Id", "invalid")
                .header("X-CholoPay-Signature", signature).contentType("application/json")
                .content("{\"amountMinor\":125,\"currency\":\"USD\",\"traceId\":\"trace\"}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service);
        mvc.perform(post("/internal/v1/inter-network/transfers").header("Idempotency-Key", "test-key")
                .header("X-CholoPay-Request-Timestamp", timestamp).header("X-CholoPay-Request-Id", requestId)
                .header("X-CholoPay-Signature", signature).contentType("application/json")
                .content("{\"amountMinor\":125,\"currency\":\"USD\",\"traceId\":\"trace\"}"))
                .andExpect(status().isAccepted());
        org.mockito.Mockito.verify(service).order(any());
    }
}
