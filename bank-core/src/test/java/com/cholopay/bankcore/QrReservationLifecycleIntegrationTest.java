package com.cholopay.bankcore;

import com.cholopay.bankcore.api.QrReservationLifecycleController;
import com.cholopay.bankcore.security.AdapterRequestAuthenticator;
import com.cholopay.bankcore.service.JdbcQrReservationService;
import com.cholopay.bankcore.service.QrReservationLifecycleService;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Tag("integration")
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "cholopay.participant-id=BANCO_COSTA",
        "PARTICIPANT_UUID=00000000-0000-4000-8000-000000000101",
        "BANK_QR_INTERBANK_CLEARING_ACCOUNT_ID=00000000-0000-4000-8000-000000000004",
        "NETWORK_ADAPTER_SECRET=test-adapter-secret"
})
class QrReservationLifecycleIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired AdapterRequestAuthenticator authenticator;
    @MockBean QrReservationLifecycleService lifecycle;

    @Test
    void rejectsUnauthenticatedCaptureAtThePublicBoundary() throws Exception {
        mvc.perform(post("/v1/qr/reservations/00000000-0000-4000-8000-000000000201/capture")
                        .header("X-Adapter-Timestamp", "0")
                        .header("X-Adapter-Request-Id", "00000000-0000-4000-8000-000000000202")
                        .header("X-Adapter-Signature", "invalid")
                        .header("Idempotency-Key", "capture-auth")
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void adapterSignatureBindsIdempotencyKeyAndConfiguredSourceParticipant() throws Exception {
        UUID transfer = UUID.fromString("00000000-0000-4000-8000-000000000201");
        UUID sourceParticipant = UUID.fromString("00000000-0000-4000-8000-000000000101");
        UUID sourceAccount = UUID.fromString("00000000-0000-4000-8000-000000000202");
        UUID centralJournal = UUID.fromString("00000000-0000-4000-8000-000000000203");
        String key = "capture-bound-key";
        var request = new QrReservationLifecycleController.LifecycleRequest(sourceParticipant, sourceAccount, 100,
                "USD", "p22-qr-v1", "a".repeat(64), "SETTLED_JOURNAL_COMMITTED", centralJournal,
                centralJournal, "b".repeat(64));
        String timestamp = Long.toString(java.time.Instant.now().getEpochSecond());
        String requestId = UUID.randomUUID().toString();
        String signature = authenticator.sign(timestamp, requestId,
                QrReservationLifecycleController.canonical("CAPTURE", transfer, key, request));
        when(lifecycle.capture(anyString(), any(UUID.class), any(UUID.class), any(UUID.class), anyLong(),
                anyString(), anyString(), anyString(), anyString(), anyString(), any(UUID.class),
                any(UUID.class), anyString())).thenThrow(new JdbcQrReservationService.IdempotencyConflictException());
        String body = "{\"source_participant_id\":\"" + sourceParticipant + "\",\"source_account_id\":\"" + sourceAccount
                + "\",\"amount_minor\":100,\"currency\":\"USD\",\"protocol_version\":\"p22-qr-v1\",\"payment_fingerprint\":\""
                + "a".repeat(64) + "\",\"central_status\":\"SETTLED_JOURNAL_COMMITTED\",\"evidence_reference\":\""
                + centralJournal + "\",\"central_journal_id\":\"" + centralJournal + "\",\"evidence_hash\":\""
                + "b".repeat(64) + "\"}";
        mvc.perform(post("/v1/qr/reservations/" + transfer + "/capture")
                        .header("X-Adapter-Timestamp", timestamp).header("X-Adapter-Request-Id", requestId)
                        .header("X-Adapter-Signature", signature).header("Idempotency-Key", key)
                        .contentType("application/json").content(body))
                .andExpect(status().isConflict());
        String changedKeyRequestId = UUID.randomUUID().toString();
        String originalKeySignature = authenticator.sign(timestamp, changedKeyRequestId,
                QrReservationLifecycleController.canonical("CAPTURE", transfer, key, request));
        mvc.perform(post("/v1/qr/reservations/" + transfer + "/capture")
                        .header("X-Adapter-Timestamp", timestamp).header("X-Adapter-Request-Id", changedKeyRequestId)
                        .header("X-Adapter-Signature", originalKeySignature).header("Idempotency-Key", "different-key")
                        .contentType("application/json").content(body))
                .andExpect(status().isUnauthorized());

        UUID wrongParticipant = UUID.fromString("00000000-0000-4000-8000-000000000204");
        var mismatchedRequest = new QrReservationLifecycleController.LifecycleRequest(wrongParticipant, sourceAccount, 100,
                "USD", "p22-qr-v1", "a".repeat(64), "SETTLED_JOURNAL_COMMITTED", centralJournal,
                centralJournal, "b".repeat(64));
        String mismatchedRequestId = UUID.randomUUID().toString();
        String mismatchedSignature = authenticator.sign(timestamp, mismatchedRequestId,
                QrReservationLifecycleController.canonical("CAPTURE", transfer, key, mismatchedRequest));
        String mismatchedBody = body.replace(sourceParticipant.toString(), wrongParticipant.toString());
        mvc.perform(post("/v1/qr/reservations/" + transfer + "/capture")
                        .header("X-Adapter-Timestamp", timestamp).header("X-Adapter-Request-Id", mismatchedRequestId)
                        .header("X-Adapter-Signature", mismatchedSignature).header("Idempotency-Key", key)
                        .contentType("application/json").content(mismatchedBody))
                .andExpect(status().isUnauthorized());
    }
}
