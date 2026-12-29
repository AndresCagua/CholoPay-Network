package com.cholopay.bankcore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
        registry.add("cholopay.oidc.allow-insecure-local", () -> "true");
        registry.add("cholopay.oidc.issuer", () -> ISSUER);
        registry.add("cholopay.oidc.audience", () -> "bank-api");
        registry.add("cholopay.oidc.jwk-set-uri", () -> ISSUER + "/jwks");
    }

    @AfterAll static void stopJwks() { JWKS.stop(0); }
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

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
                .claim("token_use", use).issueTime(Date.from(Instant.now()))
                .expirationTime(Date.from(Instant.now().plusSeconds(300))).build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(KEY));
        return jwt.serialize();
    }
}
