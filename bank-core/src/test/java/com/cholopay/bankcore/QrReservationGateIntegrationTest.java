package com.cholopay.bankcore;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Tag("integration")
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "BANK_API_TOKEN=test-token",
        "cholopay.participant-id=BANCO_COSTA",
        "PARTICIPANT_UUID=00000000-0000-4000-8000-000000000101",
        "QR_PROTOCOL_RESERVATIONS_ENABLED=false"
})
class QrReservationGateIntegrationTest {
    @Autowired MockMvc mvc;

    @Test
    void reservationResourceIsUnavailableWhenSafetyGateIsDisabled() throws Exception {
        mvc.perform(post("/v1/qr/reservations")
                        .header("Authorization", "Bearer synthetic-customer-token")
                        .header("Idempotency-Key", "qr-gate-default-off")
                        .contentType("application/json")
                        .content("{\"protocol_version\":\"p22-qr-v1\",\"transfer_id\":\"00000000-0000-4000-8000-000000000201\",\"source_account_id\":\"00000000-0000-4000-8000-000000000202\",\"amount_minor\":100,\"currency\":\"USD\",\"payment_fingerprint\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("qr_protocol_unavailable"));
        mvc.perform(get("/v1/qr/reservations/00000000-0000-4000-8000-000000000201")
                        .header("Authorization", "Bearer synthetic-customer-token"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("qr_protocol_unavailable"));
    }
}
