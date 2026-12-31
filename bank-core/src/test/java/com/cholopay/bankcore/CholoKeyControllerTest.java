package com.cholopay.bankcore;

import com.cholopay.bankcore.api.CholoKeyController;
import com.cholopay.bankcore.service.CholoKeyService;
import com.cholopay.bankcore.service.QrInterbankNetworkClient;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.time.Instant;
import java.util.UUID;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class CholoKeyControllerTest {
    private final UUID account = UUID.randomUUID();
    private final QrInterbankNetworkClient qrNetwork = mock(QrInterbankNetworkClient.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new CholoKeyController(new FakeService(), qrNetwork, "BANCO_COSTA",
            "00000000-0000-4000-8000-000000000101", "00000000-0000-4000-8000-000000000201", "bank-token", "owner-token")).build();

    @Test
    void customerTokenIsRequiredAndIdempotencyIsRequired() throws Exception {
        mvc.perform(post("/v1/keys").contentType("application/json").content(createBody()))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/v1/keys").header("Authorization", "Bearer customer-token").contentType("application/json")
                .content(createBody()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void administrativeTokenIsRejectedOnEveryCustomerScopedCholoKeyRoute() throws Exception {
        UUID keyId = UUID.randomUUID();
        String auth = "Bearer bank-token";
        mvc.perform(post("/v1/keys").header("Authorization", auth).header("Idempotency-Key", "create-1")
                        .contentType("application/json").content(createBody()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/keys/" + keyId).header("Authorization", auth))
                .andExpect(status().isNotFound());
        mvc.perform(post("/v1/keys/" + keyId + "/suspend").header("Authorization", auth).header("Idempotency-Key", "transition-1"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/v1/keys/" + keyId + "/qr").header("Authorization", auth))
                .andExpect(status().isNotFound());
        mvc.perform(post("/v1/keys/" + keyId + "/qr/dynamic").header("Authorization", auth)
                        .contentType("application/json").content(dynamicBody("order-1")))
                .andExpect(status().isNotFound());
        mvc.perform(post("/v1/qr/payments").header("Authorization", auth).header("Idempotency-Key", "payment-1")
                        .contentType("application/json").content("{\"source_account_id\":\"" + account + "\",\"payload\":\"not-a-qr\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void validCustomerBearerBehaviorAndPublicQrVerificationRemainUnchanged() throws Exception {
        UUID keyId = UUID.randomUUID();
        mvc.perform(post("/v1/keys").header("Authorization", "Bearer customer-token").header("Idempotency-Key", "create-2")
                        .contentType("application/json").content(createBody()))
                .andExpect(status().isCreated());
        mvc.perform(get("/v1/keys/" + keyId).header("Authorization", "Bearer customer-token"))
                .andExpect(status().isOk());
        mvc.perform(post("/v1/keys/" + keyId + "/suspend").header("Authorization", "Bearer customer-token").header("Idempotency-Key", "transition-2"))
                .andExpect(status().isAccepted());
        mvc.perform(get("/v1/keys/" + keyId + "/qr").header("Authorization", "Bearer customer-token"))
                .andExpect(status().isOk());
        mvc.perform(post("/v1/keys/" + keyId + "/qr/dynamic").header("Authorization", "Bearer customer-token")
                        .contentType("application/json").content(dynamicBody("order-2")))
                .andExpect(status().isCreated());
        mvc.perform(post("/v1/qr/verify").header("Authorization", "Bearer bank-token")
                        .contentType("application/json").content("{\"payload\":\"not-a-qr\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void ownerClaimRequiresDedicatedOwnerBearer() throws Exception {
        String request = "{\"transfer_id\":\"00000000-0000-4000-8000-000000000001\","
                + "\"idempotency_key\":\"owner-claim-1\","
                + "\"destination_participant_id\":\"00000000-0000-4000-8000-000000000102\","
                + "\"destination_account_id\":\"00000000-0000-4000-8000-000000000103\","
                + "\"qr_key_id\":\"00000000-0000-4000-8000-000000000104\","
                + "\"amount_minor\":125,\"currency\":\"USD\",\"qr_kind\":\"STATIC\","
                + "\"qr_payload_hash\":\"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\"}";
        mvc.perform(post("/v1/qr/owner-claims").contentType("application/json").content(request))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/v1/qr/owner-claims").header("Authorization", "Bearer owner-token")
                        .contentType("application/json").content(request))
                .andExpect(status().isAccepted());
    }

    @Test
    void durableOwnerRejectionIsForwardedToNetworkBeforeReturningAccepted() throws Exception {
        UUID transfer=UUID.randomUUID(), decision=UUID.randomUUID();
        String authorizationReference="qr-owner-expired:"+decision;
        FakeService service=new FakeService();
        service.ownerClaimResult=new CholoKeyService.OwnerClaim(transfer,"owner-claim",UUID.fromString("00000000-0000-4000-8000-000000000102"),account,UUID.randomUUID(),"DYNAMIC","b".repeat(64),UUID.randomUUID(),Instant.now().minusSeconds(1),125,"USD","expired",false,"REJECTED_TERMINAL_EVIDENCE",decision,authorizationReference);
        MockMvc rejectionMvc=MockMvcBuilders.standaloneSetup(new CholoKeyController(service,qrNetwork,"BANCO_SIERRA",
                "00000000-0000-4000-8000-000000000102","00000000-0000-4000-8000-000000000201","bank-token","owner-token")).build();
        String request="{\"transfer_id\":\""+transfer+"\",\"idempotency_key\":\"owner-claim\",\"destination_participant_id\":\"00000000-0000-4000-8000-000000000102\",\"destination_account_id\":\""+account+"\",\"qr_key_id\":\""+UUID.randomUUID()+"\",\"amount_minor\":125,\"currency\":\"USD\",\"qr_kind\":\"DYNAMIC\",\"qr_payload_hash\":\""+"b".repeat(64)+"\",\"qr_payload_id\":\""+UUID.randomUUID()+"\",\"qr_expires_at\":\""+Instant.now().minusSeconds(1)+"\",\"qr_reference\":\"expired\"}";

        rejectionMvc.perform(post("/v1/qr/owner-claims").header("Authorization","Bearer owner-token").contentType("application/json").content(request))
                .andExpect(status().isAccepted());

        verify(qrNetwork).ownerRejected(transfer,UUID.fromString("00000000-0000-4000-8000-000000000102"),decision,authorizationReference);
    }

    private String createBody() {
        return "{\"accountId\":\"" + account + "\",\"keyType\":\"PHONE\",\"keyValue\":\"+593990000001\"}";
    }

    private String dynamicBody(String reference) {
        return "{\"amountMinor\":100,\"reference\":\"" + reference + "\",\"expiresAt\":\"" + Instant.now().plusSeconds(60) + "\"}";
    }

    private class FakeService implements CholoKeyService {
        private OwnerClaim ownerClaimResult;
        public Key create(String p, UUID pu, UUID n, String t, UUID a, String type, String value, String kind, String idem) { return new Key(UUID.randomUUID(), type, value, a, "PERSONAL", "ACTIVE", 1); }
        public Key get(String p, UUID pu, String t, UUID id) { return new Key(id, "PHONE", "+593990000001", account, "PERSONAL", "ACTIVE", 1); }
        public void transition(String p, UUID pu, String t, UUID id, String action, String idem) {}
        public String staticQr(String p, UUID pu, String t, UUID id) { return "cholokey.qr.v1.static"; }
        public String dynamicQr(String p, UUID pu, String t, UUID id, long amount, String ref, Instant exp) { return "cholokey.qr.v1.dynamic"; }
        public Verification verifyQr(String payload) { return new Verification(false, "payload_no_reconocido", null, 0, null, null); }
        public OwnerClaim claimOwnerQr(String ownerToken, UUID transferId, UUID destinationParticipantId,
                                       UUID destinationAccountId, UUID requestedKeyId, long amountMinor,
                                       String currency, String kind, String payloadHash, UUID payloadId,
                                       Instant expiresAt, String reference, String idempotencyKey) {
            return ownerClaimResult != null ? ownerClaimResult : new OwnerClaim(transferId, idempotencyKey, destinationParticipantId, destinationAccountId,
                    requestedKeyId, kind, payloadHash, payloadId, expiresAt, amountMinor, currency, reference, false);
        }
        public PaymentResult payQrForCustomer(String participant, UUID participantUuid, UUID sourceNetwork, UUID customerId,
                                              UUID sourceAccountId, String payload, Long amountMinor, String idempotencyKey) {
            throw new UnsupportedOperationException();
        }
        public PaymentResult payQr(String participant, UUID participantUuid, UUID sourceNetwork, String customerToken,
                                   UUID sourceAccountId, String payload, Long amountMinor, String idempotencyKey) {
            return new PaymentResult(UUID.randomUUID(), null, UUID.randomUUID(), "PENDING", amountMinor == null ? 100 : amountMinor, "USD", null);
        }
    }
}
