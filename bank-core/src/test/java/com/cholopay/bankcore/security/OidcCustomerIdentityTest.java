package com.cholopay.bankcore.security;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OidcCustomerIdentityTest {
    private static final String ISSUER = "https://identity.example.test";
    private static final String AUDIENCE = "bank-api";
    private static final String PARTICIPANT = "bank-a";

    private Jwt token(String issuer, List<String> audiences) {
        return Jwt.withTokenValue("access-token").header("alg", "RS256")
                .issuer(issuer).subject("customer-subject").audience(audiences).claim("token_use", "access")
                .issuedAt(Instant.now().minusSeconds(10)).expiresAt(Instant.now().plusSeconds(300)).build();
    }

    @Test
    void validAccessTokenResolvesOnlyBoundParticipant() {
        JwtDecoder decoder = mock(JwtDecoder.class);
        when(decoder.decode("access-token")).thenReturn(token(ISSUER, List.of(AUDIENCE)));
        UUID customer = UUID.randomUUID();
        OidcCustomerIdentity identity = new OidcCustomerIdentity(decoder, ISSUER, AUDIENCE,
                (participant, issuer, subject) -> PARTICIPANT.equals(participant) && ISSUER.equals(issuer)
                        && "customer-subject".equals(subject) ? Optional.of(customer) : Optional.empty());
        assertEquals(customer, identity.resolve("access-token", PARTICIPANT));
        assertThrows(SecurityException.class, () -> identity.resolve("access-token", "bank-b"));
    }

    @Test
    void sessionIdIsStableAcrossTokenRotationAndDistinctAcrossSubjectsAndBindings() {
        JwtDecoder decoder = mock(JwtDecoder.class);
        Jwt first = token(ISSUER, List.of(AUDIENCE));
        Jwt second = Jwt.withTokenValue("rotated-token").header("alg", "RS256").issuer(ISSUER)
                .subject("customer-subject").audience(List.of(AUDIENCE)).claim("token_use", "access")
                .issuedAt(Instant.now().minusSeconds(2)).expiresAt(Instant.now().plusSeconds(300)).build();
        Jwt otherSubject = Jwt.withTokenValue("other-subject").header("alg", "RS256").issuer(ISSUER)
                .subject("another-subject").audience(List.of(AUDIENCE)).claim("token_use", "access")
                .issuedAt(Instant.now().minusSeconds(2)).expiresAt(Instant.now().plusSeconds(300)).build();
        when(decoder.decode("first")).thenReturn(first);
        when(decoder.decode("rotated")).thenReturn(second);
        when(decoder.decode("other")).thenReturn(otherSubject);
        UUID customer = UUID.randomUUID();
        OidcCustomerIdentity identity = new OidcCustomerIdentity(decoder, ISSUER, AUDIENCE,
                (participant, issuer, subject) -> Optional.of(PARTICIPANT.equals(participant) && "customer-subject".equals(subject)
                        ? customer : UUID.nameUUIDFromBytes((participant + subject).getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        assertEquals(identity.sessionId("first", PARTICIPANT), identity.sessionId("rotated", PARTICIPANT));
        assertNotEquals(identity.sessionId("first", PARTICIPANT), identity.sessionId("other", PARTICIPANT));
        assertNotEquals(identity.sessionId("first", PARTICIPANT), identity.sessionId("first", "bank-b"));
        assertEquals(customer, identity.resolve("first", PARTICIPANT));
    }

    @Test
    void signedAccessTokenRequiresTheTrustedSigningKey() throws Exception {
        java.security.KeyPairGenerator generator = java.security.KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        java.security.KeyPair trusted = generator.generateKeyPair();
        java.security.KeyPair other = generator.generateKeyPair();
        var claims = new com.nimbusds.jwt.JWTClaimsSet.Builder().issuer(ISSUER).subject("customer-subject")
                .audience(AUDIENCE).claim("token_use", "access").issueTime(java.util.Date.from(Instant.now()))
                .expirationTime(java.util.Date.from(Instant.now().plusSeconds(300))).build();
        var signed = new com.nimbusds.jwt.SignedJWT(new com.nimbusds.jose.JWSHeader(com.nimbusds.jose.JWSAlgorithm.RS256), claims);
        signed.sign(new com.nimbusds.jose.crypto.RSASSASigner((java.security.interfaces.RSAPrivateKey) trusted.getPrivate()));
        String compact = signed.serialize();
        UUID customer = UUID.randomUUID();
        OidcCustomerIdentity.Bindings bindings = (participant, issuer, subject) -> Optional.of(customer);
        var trustedDecoder = org.springframework.security.oauth2.jwt.NimbusJwtDecoder
                .withPublicKey((java.security.interfaces.RSAPublicKey) trusted.getPublic()).build();
        var otherDecoder = org.springframework.security.oauth2.jwt.NimbusJwtDecoder
                .withPublicKey((java.security.interfaces.RSAPublicKey) other.getPublic()).build();
        assertEquals(customer, new OidcCustomerIdentity(trustedDecoder, ISSUER, AUDIENCE, bindings).resolve(compact, PARTICIPANT));
        assertThrows(SecurityException.class,
                () -> new OidcCustomerIdentity(otherDecoder, ISSUER, AUDIENCE, bindings).resolve(compact, PARTICIPANT));
    }

    @Test
    void idTokenCannotBeUsedAsAnAccessTokenEvenWithBankAudience() {
        JwtDecoder decoder = mock(JwtDecoder.class);
        Jwt idToken = Jwt.withTokenValue("id-token").header("alg", "RS256")
                .issuer(ISSUER).subject("customer-subject").audience(List.of(AUDIENCE)).claim("token_use", "id")
                .issuedAt(Instant.now().minusSeconds(10)).expiresAt(Instant.now().plusSeconds(300)).build();
        Jwt ambiguous = Jwt.withTokenValue("ambiguous").header("alg", "RS256")
                .issuer(ISSUER).subject("customer-subject").audience(List.of(AUDIENCE))
                .issuedAt(Instant.now().minusSeconds(10)).expiresAt(Instant.now().plusSeconds(300)).build();
        when(decoder.decode("id-token")).thenReturn(idToken);
        when(decoder.decode("ambiguous")).thenReturn(ambiguous);
        var bindings = mock(OidcCustomerIdentity.Bindings.class);
        var identity = new OidcCustomerIdentity(decoder, ISSUER, AUDIENCE, bindings);
        assertThrows(SecurityException.class, () -> identity.resolve("id-token", PARTICIPANT));
        assertThrows(SecurityException.class, () -> identity.resolve("ambiguous", PARTICIPANT));
        verifyNoInteractions(bindings);
    }

    @Test
    void expiredOrUnverifiableTokenCannotResolveAValidBinding() {
        JwtDecoder decoder = mock(JwtDecoder.class);
        Jwt expired = Jwt.withTokenValue("expired").header("alg", "RS256")
                .issuer(ISSUER).subject("customer-subject").audience(List.of(AUDIENCE)).claim("token_use", "access")
                .issuedAt(Instant.now().minusSeconds(600)).expiresAt(Instant.now().minusSeconds(300)).build();
        when(decoder.decode("expired")).thenReturn(expired);
        when(decoder.decode("bad-signature")).thenThrow(new org.springframework.security.oauth2.jwt.BadJwtException("invalid"));
        OidcCustomerIdentity.Bindings bindings = mock(OidcCustomerIdentity.Bindings.class);
        OidcCustomerIdentity identity = new OidcCustomerIdentity(decoder, ISSUER, AUDIENCE, bindings);
        assertThrows(SecurityException.class, () -> identity.resolve("expired", PARTICIPANT));
        assertThrows(SecurityException.class, () -> identity.resolve("bad-signature", PARTICIPANT));
        verifyNoInteractions(bindings);
    }

    @Test
    void wrongIssuerOrAudienceCannotResolveAValidBinding() {
        JwtDecoder decoder = mock(JwtDecoder.class);
        when(decoder.decode("bad-issuer")).thenReturn(token("https://other.example.test", List.of(AUDIENCE)));
        when(decoder.decode("bad-audience")).thenReturn(token(ISSUER, List.of("other-api")));
        OidcCustomerIdentity identity = new OidcCustomerIdentity(decoder, ISSUER, AUDIENCE,
                (participant, issuer, subject) -> Optional.of(UUID.randomUUID()));
        assertThrows(SecurityException.class, () -> identity.resolve("bad-issuer", PARTICIPANT));
        assertThrows(SecurityException.class, () -> identity.resolve("bad-audience", PARTICIPANT));
    }
}
