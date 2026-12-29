package com.cholopay.bankcore.security;

import java.net.URI;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

@Configuration(proxyBeanMethods = false)
public class OidcIdentityConfiguration {
    @Bean
    @ConditionalOnProperty(prefix = "cholopay.oidc", name = {"issuer", "audience", "jwk-set-uri"})
    OidcCustomerIdentity oidcCustomerIdentity(JdbcTemplate jdbc, Environment environment,
            @Value("${cholopay.oidc.issuer}") String issuer,
            @Value("${cholopay.oidc.audience}") String audience,
            @Value("${cholopay.oidc.jwk-set-uri}") String jwkSetUri,
            @Value("${cholopay.oidc.allow-insecure-local:false}") boolean allowInsecureLocal) {
        boolean localHttp = allowInsecureLocal && environment.acceptsProfiles(Profiles.of("local"));
        validateEndpoint(issuer, localHttp);
        validateEndpoint(jwkSetUri, localHttp);
        if (audience.isBlank()) throw new IllegalArgumentException("OIDC audience is required");
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri)
                .jwtProcessorCustomizer(processor -> processor.setJWSTypeVerifier((type, context) -> {
                    if (type != null && !"JWT".equalsIgnoreCase(type.toString())
                            && !"at+jwt".equalsIgnoreCase(type.toString())) {
                        throw new com.nimbusds.jose.proc.BadJOSEException("unsupported JWT type");
                    }
                })).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
        return new OidcCustomerIdentity(decoder, issuer, audience, (participant, tokenIssuer, subject) ->
                jdbc.query("SELECT b.customer_id FROM customer_identity_binding b JOIN public_customer c ON c.id = b.customer_id "
                                + "WHERE b.participant_id = ? AND c.participant_id = ? AND b.issuer = ? AND b.subject = ? AND b.active = TRUE",
                        (rs, row) -> rs.getObject(1, UUID.class), participant, participant, tokenIssuer, subject)
                        .stream().findFirst());
    }

    private static void validateEndpoint(String value, boolean allowHttp) {
        URI uri;
        try { uri = URI.create(value); }
        catch (RuntimeException ex) { throw new IllegalArgumentException("invalid OIDC endpoint"); }
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null || uri.getQuery() != null
                || !("https".equalsIgnoreCase(uri.getScheme()) || (allowHttp && "http".equalsIgnoreCase(uri.getScheme())))) {
            throw new IllegalArgumentException("OIDC endpoints require HTTPS outside local development");
        }
    }
}
