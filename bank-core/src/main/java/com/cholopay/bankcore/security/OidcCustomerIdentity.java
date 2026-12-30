package com.cholopay.bankcore.security;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/** Resolves a verified access token to an explicitly linked bank customer. */
public final class OidcCustomerIdentity {
    @FunctionalInterface
    public interface Bindings {
        Optional<UUID> findActive(String participant, String issuer, String subject);
    }

    private final JwtDecoder decoder;
    private final String issuer;
    private final String audience;
    private final Bindings bindings;

    public OidcCustomerIdentity(JwtDecoder decoder, String issuer, String audience, Bindings bindings) {
        if (decoder == null || issuer == null || issuer.isBlank() || audience == null || audience.isBlank() || bindings == null) {
            throw new IllegalArgumentException("OIDC identity configuration is incomplete");
        }
        this.decoder = decoder;
        this.issuer = issuer;
        this.audience = audience;
        this.bindings = bindings;
    }

    /** Verified identity values used for customer-scoped authorization and stable session derivation. */
    public record VerifiedPrincipal(String participant, String issuer, String subject, UUID customerId) {}

    /** Derives a stable opaque identifier without incorporating bearer credentials. */
    public String sessionId(String accessToken, String participant) {
        VerifiedPrincipal principal = verifiedPrincipal(accessToken, participant);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String value : new String[] { principal.participant(), principal.issuer(), principal.subject(), principal.customerId().toString() }) {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    /** The decoder must be configured to verify signatures against the trusted issuer. */
    public UUID resolve(String accessToken, String participant) {
        return verifiedPrincipal(accessToken, participant).customerId();
    }

    private VerifiedPrincipal verifiedPrincipal(String accessToken, String participant) {
        if (accessToken == null || accessToken.isBlank() || participant == null || participant.isBlank()) {
            throw new SecurityException("customer authorization is invalid");
        }
        Jwt jwt;
        try {
            jwt = decoder.decode(accessToken);
        } catch (JwtException ex) {
            throw new SecurityException("customer authorization is invalid", ex);
        }
        Instant now = Instant.now();
        if (jwt == null || !isAccessToken(jwt) || jwt.getIssuer() == null || !issuer.equals(jwt.getIssuer().toString())
                || jwt.getAudience() == null || !jwt.getAudience().contains(audience)
                || jwt.getSubject() == null || jwt.getSubject().isBlank()
                || jwt.getExpiresAt() == null || !jwt.getExpiresAt().isAfter(now)
                || (jwt.getNotBefore() != null && jwt.getNotBefore().isAfter(now))) {
            throw new SecurityException("customer authorization is invalid");
        }
        UUID customerId = bindings.findActive(participant, issuer, jwt.getSubject())
                .orElseThrow(() -> new SecurityException("customer authorization is invalid"));
        return new VerifiedPrincipal(participant, issuer, jwt.getSubject(), customerId);
    }

    private static boolean isAccessToken(Jwt jwt) {
        Object use = jwt.getClaims().get("token_use");
        if (use != null) return "access".equals(use);
        Object type = jwt.getHeaders().get("typ");
        return type instanceof String && "at+jwt".equalsIgnoreCase((String) type);
    }
}
