package com.cholopay.bankcore.api;

import com.cholopay.bankcore.security.AdapterHmacKeyRing;
import com.cholopay.bankcore.security.AdapterRequestAuthenticator;
import com.cholopay.bankcore.service.ReceiverCreditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.IOException;
import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ReceiverCreditControllerTest {
    private static final String PROXY_IP = "172.30.11.2";
    private static final String GATEWAY_IP = "172.30.11.4";
    private static final String TIMESTAMP = "1700000000";
    private static final String REQUEST_ID = "00000000-0000-4000-8000-000000000301";
    private static final String SIGNATURE = "synthetic-signature";

    private ReceiverCreditService service;
    private AdapterRequestAuthenticator authenticator;
    private MockMvc mvc;
    private ReceiverCreditController.ReceiverCreditRequest request;
    private String body;

    @BeforeEach
    void setUp() {
        service = mock(ReceiverCreditService.class);
        authenticator = mock(AdapterRequestAuthenticator.class);
        mvc = MockMvcBuilders.standaloneSetup(
                new ReceiverCreditController(service, authenticator, PROXY_IP)).build();
        request = new ReceiverCreditController.ReceiverCreditRequest(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 100);
        body = "{\"deliveryId\":\"" + request.deliveryId() + "\",\"eventId\":\"" + request.eventId()
                + "\",\"transferId\":\"" + request.transferId() + "\",\"destinationAccountId\":\""
                + request.destinationAccountId() + "\",\"clearingAccountId\":\"" + request.clearingAccountId()
                + "\",\"amountMinor\":100}";
    }

    @Test
    void keyFileReadFailureReturnsRetryable503WithoutApplyingCredit() throws Exception {
        when(authenticator.verify(TIMESTAMP, REQUEST_ID, ReceiverCreditController.canonical(request), SIGNATURE))
                .thenThrow(new AdapterHmacKeyRing.KeyFileReadException("unavailable", new IOException("missing")));

        mvc.perform(receiverRequest(PROXY_IP, "cholonet"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1"));

        verifyNoInteractions(service);
    }

    @Test
    void invalidSignatureRemains401WithoutApplyingCredit() throws Exception {
        when(authenticator.verify(TIMESTAMP, REQUEST_ID, ReceiverCreditController.canonical(request), SIGNATURE))
                .thenReturn(false);

        mvc.perform(receiverRequest(PROXY_IP, "cholonet"))
                .andExpect(status().isUnauthorized());

        verifyNoInteractions(service);
    }

    @Test
    void gatewayCannotForgeProxyHeadersToReachReceiverCredit() throws Exception {
        mvc.perform(receiverRequest(GATEWAY_IP, "cholonet")
                        .header("X-Forwarded-For", PROXY_IP))
                .andExpect(status().isForbidden());

        verifyNoInteractions(authenticator, service);
    }

    @Test
    void designatedProxyCanApplyAValidSignedCredit() throws Exception {
        var receipt = new ReceiverCreditService.Receipt(request.deliveryId(), request.eventId(), request.transferId(),
                UUID.randomUUID(), "APPLIED");
        when(authenticator.verify(TIMESTAMP, REQUEST_ID, ReceiverCreditController.canonical(request), SIGNATURE))
                .thenReturn(true);
        when(service.apply(request.deliveryId(), request.eventId(), request.transferId(), request.destinationAccountId(),
                request.clearingAccountId(), request.amountMinor())).thenReturn(receipt);

        mvc.perform(receiverRequest(PROXY_IP, "cholonet"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deliveryId").value(request.deliveryId().toString()));

        verify(service).apply(request.deliveryId(), request.eventId(), request.transferId(),
                request.destinationAccountId(), request.clearingAccountId(), request.amountMinor());
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder receiverRequest(
            String remoteAddress, String transportPeer) {
        return post("/internal/v1/receiver-credits")
                .with(servletRequest -> {
                    servletRequest.setRemoteAddr(remoteAddress);
                    return servletRequest;
                })
                .header("X-CholoPay-Request-Timestamp", TIMESTAMP)
                .header("X-CholoPay-Request-Id", REQUEST_ID)
                .header("X-CholoPay-Signature", SIGNATURE)
                .header("X-Transport-Peer", transportPeer)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }
}
