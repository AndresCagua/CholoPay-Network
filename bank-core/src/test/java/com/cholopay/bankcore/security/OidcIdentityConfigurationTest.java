package com.cholopay.bankcore.security;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class OidcIdentityConfigurationTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(OidcIdentityConfiguration.class)
            .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class));

    @Test
    void identityIsUnavailableByDefault() {
        context.run(result -> assertThat(result).doesNotHaveBean(OidcCustomerIdentity.class));
    }

    @Test
    void completeSecureConfigurationCreatesResolverWithoutFetchingKeysAtStartup() {
        context.withPropertyValues("cholopay.oidc.issuer=https://identity.example.test",
                        "cholopay.oidc.audience=bank-api",
                        "cholopay.oidc.jwk-set-uri=https://identity.example.test/jwks")
                .run(result -> assertThat(result).hasSingleBean(OidcCustomerIdentity.class));
    }

    @Test
    void incompleteAndInsecureConfigurationNeverCreateResolver() {
        context.withPropertyValues("cholopay.oidc.issuer=https://identity.example.test")
                .run(result -> assertThat(result).doesNotHaveBean(OidcCustomerIdentity.class));
        context.withPropertyValues("cholopay.oidc.issuer=http://identity.example.test",
                        "cholopay.oidc.audience=bank-api",
                        "cholopay.oidc.jwk-set-uri=http://identity.example.test/jwks")
                .run(result -> assertThat(result).hasFailed());
    }
}
