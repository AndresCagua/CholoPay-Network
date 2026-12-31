package com.cholopay.bankcore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.cholopay.bankcore.service.CholoKeyDirectoryClient;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.Mockito.when;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Tag("integration")
@SpringBootTest
@AutoConfigureMockMvc(print = org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint.NONE, printOnlyOnFailure = false)
@org.springframework.test.context.ActiveProfiles("local")
class OidcWalletAccountIntegrationTest {
    private static final RSAKey KEY;
    private static final HttpServer JWKS;
    private static final String ISSUER;
    private static final UUID CLEARING = UUID.randomUUID();
    static {
        try {
            KEY = new RSAKeyGenerator(2048).keyID("test-key").generate();
            JWKS = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            ISSUER = "http://127.0.0.1:" + JWKS.getAddress().getPort();
            byte[] keys = new JWKSet(KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            JWKS.createContext("/jwks", exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, keys.length);
                try (var out = exchange.getResponseBody()) { out.write(keys); }
            });
            JWKS.start();
        } catch (Exception e) { throw new ExceptionInInitializerError(e); }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("BANK_API_TOKEN", () -> "identity-admin");
        registry.add("cholopay.participant-id", () -> "IDENTITY_TEST");
        registry.add("PARTICIPANT_UUID", () -> "00000000-0000-4000-8000-000000000011");
        registry.add("NETWORK_ID", () -> "00000000-0000-4000-8000-000000000021");
        registry.add("cholopay.qr-reservations-enabled", () -> "true");
        registry.add("cholopay.qr-reservations.interbank-clearing-account-id", CLEARING::toString);
        registry.add("cholopay.qr-recovery.poll-delay-ms", () -> "3600000");
        registry.add("cholopay.qr-network.base-url", () -> "http://127.0.0.1:1");
        registry.add("cholopay.qr-network.hmac-secret", () -> "test-hmac");
        registry.add("cholopay.qr-network.participant-token", () -> "test-qr-participant");
        registry.add("cholopay.oidc.allow-insecure-local", () -> "true");
        registry.add("cholopay.oidc.issuer", () -> ISSUER);
        registry.add("cholopay.oidc.audience", () -> "bank-api");
        registry.add("cholopay.oidc.jwk-set-uri", () -> ISSUER + "/jwks");
    }

    @AfterAll static void stopJwks() { JWKS.stop(0); }
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @MockBean CholoKeyDirectoryClient directory;

    @Test
    void signedAccessTokenReturnsOnlyBoundAccountsAndRejectsOtherCredentials() throws Exception {
        JsonNode alice = createCustomer();
        JsonNode bob = createCustomer();
        String aliceSubject = "alice-" + UUID.randomUUID();
        String bobSubject = "bob-" + UUID.randomUUID();
        bind(alice.path("customer_id").asText(), aliceSubject);
        bind(bob.path("customer_id").asText(), bobSubject);
        String aliceAccount = alice.path("accounts").get(0).path("account_id").asText();
        String bobAccount = bob.path("accounts").get(0).path("account_id").asText();
        mvc.perform(get("/v1/wallet/accounts").header("Authorization", "Bearer " + token(aliceSubject, "access", "bank-api")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accounts.length()").value(1))
                .andExpect(jsonPath("$.accounts[0].account_id").value(aliceAccount));
        mvc.perform(get("/v1/wallet/accounts").header("Authorization", "Bearer " + typedAccessToken(aliceSubject)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accounts[0].account_id").value(aliceAccount));
        mvc.perform(get("/v1/wallet/accounts").header("Authorization", "Bearer " + token(bobSubject, "access", "bank-api")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accounts.length()").value(1))
                .andExpect(jsonPath("$.accounts[0].account_id").value(bobAccount));
        mvc.perform(get("/v1/wallet/accounts").header("Authorization", "Bearer " + token(aliceSubject, "id", "bank-api")))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/wallet/accounts").header("Authorization", "Bearer " + token(aliceSubject, "access", "other-api")))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/wallet/accounts").header("Authorization", "Bearer " + token("unknown", "access", "bank-api")))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/wallet/accounts").header("Authorization", "Bearer identity-admin"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void qrPaymentReplaysAcrossRefreshedAccessTokensAndLegacyBearer() throws Exception {
        JsonNode payer = createCustomer();
        JsonNode receiver = createCustomer();
        String subject = "qr-payer-" + UUID.randomUUID();
        bind(payer.path("customer_id").asText(), subject);
        UUID source = UUID.fromString(payer.path("accounts").get(0).path("account_id").asText());
        UUID destination = UUID.fromString(receiver.path("accounts").get(0).path("account_id").asText());
        jdbc.update("UPDATE ledger_account SET posted_balance_minor=1000 WHERE id=?", source);
        UUID key = UUID.randomUUID();
        when(directory.get(key)).thenReturn(new CholoKeyDirectoryClient.DirectoryEntry(key,
                UUID.fromString("00000000-0000-4000-8000-000000000021"),
                UUID.fromString("00000000-0000-4000-8000-000000000011"),
                "email", "receiver@example.test", destination.toString(), "PERSONAL", "ACTIVE", 1));
        String qrBody = mvc.perform(get("/v1/keys/" + key + "/qr")
                .header("Authorization", "Bearer " + receiver.path("access_token").asText()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String payload = mapper.readTree(qrBody).path("payload").asText();
        String body = mapper.writeValueAsString(java.util.Map.of("source_account_id", source,
                "payload", payload, "amount_minor", 250));
        String idempotency = "oidc-qr-" + UUID.randomUUID();
        String firstToken = token(subject, "access", "bank-api");
        String refreshedToken = token(subject, "access", "bank-api");
        assertNotEquals(firstToken, refreshedToken);
        JsonNode other = createCustomer();
        String otherSubject = "other-" + UUID.randomUUID();
        bind(other.path("customer_id").asText(), otherSubject);
        for (String rejected : java.util.List.of(token(subject, "id", "bank-api"),
                token(otherSubject, "access", "bank-api"), payer.path("access_token").asText())) {
            mvc.perform(post("/v1/wallet/qr/payments").header("Authorization", "Bearer " + rejected)
                    .header("Idempotency-Key", idempotency).contentType("application/json").content(body))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(get("/v1/accounts/" + source + "/balance")
                .header("Authorization", "Bearer " + payer.path("access_token").asText()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available_balance_minor").value(1000));
        mvc.perform(get("/v1/accounts/" + destination + "/balance")
                .header("Authorization", "Bearer " + receiver.path("access_token").asText()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available_balance_minor").value(0));
        JsonNode first = qrPayment("/v1/wallet/qr/payments", firstToken, idempotency, body);
        JsonNode refreshed = qrPayment("/v1/wallet/qr/payments", refreshedToken, idempotency, body);
        JsonNode legacy = qrPayment("/v1/qr/payments", payer.path("access_token").asText(), idempotency, body);
        assertEquals(first.path("transfer_id"), refreshed.path("transfer_id"));
        assertEquals(first.path("journal_id"), refreshed.path("journal_id"));
        assertEquals(first.path("transfer_id"), legacy.path("transfer_id"));
        assertEquals(first.path("journal_id"), legacy.path("journal_id"));
        mvc.perform(get("/v1/accounts/" + source + "/balance")
                .header("Authorization", "Bearer " + payer.path("access_token").asText()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available_balance_minor").value(750));
        mvc.perform(get("/v1/accounts/" + destination + "/balance")
                .header("Authorization", "Bearer " + receiver.path("access_token").asText()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available_balance_minor").value(250));
        String legacyFirstKey = "legacy-first-" + UUID.randomUUID();
        JsonNode legacyFirst = qrPayment("/v1/qr/payments", payer.path("access_token").asText(), legacyFirstKey, body);
        JsonNode oidcReplay = qrPayment("/v1/wallet/qr/payments", refreshedToken, legacyFirstKey, body);
        assertEquals(legacyFirst.path("transfer_id"), oidcReplay.path("transfer_id"));
        assertEquals(legacyFirst.path("journal_id"), oidcReplay.path("journal_id"));
        mvc.perform(get("/v1/accounts/" + source + "/balance")
                .header("Authorization", "Bearer " + payer.path("access_token").asText()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available_balance_minor").value(500));
        mvc.perform(get("/v1/accounts/" + destination + "/balance")
                .header("Authorization", "Bearer " + receiver.path("access_token").asText()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available_balance_minor").value(500));
    }

    @Test
    void interbankQrRemainsPendingAndReplaysAfterRefreshAndLegacy() throws Exception {
        JsonNode payer = createCustomer();
        String subject = "remote-payer-" + UUID.randomUUID();
        bind(payer.path("customer_id").asText(), subject);
        UUID source = UUID.fromString(payer.path("accounts").get(0).path("account_id").asText());
        jdbc.update("UPDATE ledger_account SET posted_balance_minor=1000 WHERE id=?", source);
        jdbc.update("INSERT INTO ledger_account(id,owner_ref,currency,posted_balance_minor,reserved_balance_minor,participant_id) "
                + "VALUES (?, 'qr-test-clearing', 'USD', 0, 0, 'IDENTITY_TEST') ON CONFLICT (id) DO NOTHING", CLEARING);
        UUID key = UUID.randomUUID();
        UUID payloadId = UUID.randomUUID();
        UUID destination = UUID.randomUUID();
        when(directory.get(key)).thenReturn(new CholoKeyDirectoryClient.DirectoryEntry(key,
                UUID.fromString("00000000-0000-4000-8000-000000000202"),
                UUID.fromString("00000000-0000-4000-8000-000000000102"), "email", "remote@example.test",
                destination.toString(), "PERSONAL", "ACTIVE", 1));
        var data = java.util.Map.of("version", "1", "kind", "DYNAMIC", "synthetic", true,
                "payload_id", payloadId, "key_id", key, "amount_minor", 250,
                "reference", "remote-qr", "expires_at", Instant.now().plusSeconds(300).toString());
        String payload = "cholokey.qr.v1." + java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(mapper.writeValueAsBytes(data));
        String body = mapper.writeValueAsString(java.util.Map.of("source_account_id", source, "payload", payload));
        String idempotency = "remote-" + UUID.randomUUID();
        String firstToken = token(subject, "access", "bank-api");
        String refreshedToken = token(subject, "access", "bank-api");
        assertNotEquals(firstToken, refreshedToken);
        JsonNode first = pendingQrPayment("/v1/wallet/qr/payments", firstToken, idempotency, body);
        JsonNode refreshed = pendingQrPayment("/v1/wallet/qr/payments", refreshedToken, idempotency, body);
        JsonNode legacy = pendingQrPayment("/v1/qr/payments", payer.path("access_token").asText(), idempotency, body);
        assertEquals(first.path("transfer_id"), refreshed.path("transfer_id"));
        assertEquals(first.path("transfer_id"), legacy.path("transfer_id"));
        assertEquals(first.path("event_id"), refreshed.path("event_id"));
        assertEquals(first.path("event_id"), legacy.path("event_id"));
        UUID transfer = UUID.fromString(first.path("transfer_id").asText());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM balance_reservation WHERE transfer_id=? AND status='ACTIVE'", Integer.class, transfer));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM qr_reservation_operation WHERE transfer_id=? AND operation_type='RESERVE'", Integer.class, transfer));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM qr_interbank_work WHERE transfer_id=? AND status='PENDING'", Integer.class, transfer));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM journal WHERE transaction_id=?", Integer.class, transfer));
        mvc.perform(get("/v1/accounts/" + source + "/balance")
                .header("Authorization", "Bearer " + payer.path("access_token").asText()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available_balance_minor").value(750));
    }

    private JsonNode pendingQrPayment(String path, String bearer, String idempotency, String body) throws Exception {
        return mapper.readTree(mvc.perform(post(path).header("Authorization", "Bearer " + bearer)
                .header("Idempotency-Key", idempotency).contentType("application/json").content(body))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.state").value("PENDING"))
                .andExpect(jsonPath("$.journal_id").doesNotExist()).andExpect(jsonPath("$.event_id").isNotEmpty())
                .andReturn().getResponse().getContentAsString());
    }

    private JsonNode qrPayment(String path, String bearer, String idempotency, String body) throws Exception {
        return mapper.readTree(mvc.perform(post(path).header("Authorization", "Bearer " + bearer)
                .header("Idempotency-Key", idempotency).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("COMPLETED"))
                .andReturn().getResponse().getContentAsString());
    }

    private JsonNode createCustomer() throws Exception {
        String body = "{\"synthetic_reference\":\"oidc-" + UUID.randomUUID() + "\"}";
        String response = mvc.perform(post("/v1/customers").header("Authorization", "Bearer identity-admin")
                .contentType("application/json").content(body)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(response);
    }

    private void bind(String customerId, String subject) throws Exception {
        String body = mapper.writeValueAsString(java.util.Map.of("issuer", ISSUER, "subject", subject, "customer_id", customerId));
        mvc.perform(post("/internal/v1/customer-identity-bindings").header("Authorization", "Bearer identity-admin")
                .contentType("application/json").content(body)).andExpect(status().isCreated());
    }

    private String typedAccessToken(String subject) throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer(ISSUER).subject(subject).audience("bank-api")
                .issueTime(Date.from(Instant.now())).expirationTime(Date.from(Instant.now().plusSeconds(300))).build();
        var header = new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID())
                .type(new com.nimbusds.jose.JOSEObjectType("at+jwt")).build();
        var jwt = new SignedJWT(header, claims);
        jwt.sign(new RSASSASigner(KEY));
        return jwt.serialize();
    }

    private String token(String subject, String use, String audience) throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer(ISSUER).subject(subject).audience(audience)
                .claim("token_use", use).jwtID(UUID.randomUUID().toString()).issueTime(Date.from(Instant.now()))
                .expirationTime(Date.from(Instant.now().plusSeconds(300))).build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(KEY));
        return jwt.serialize();
    }
}
