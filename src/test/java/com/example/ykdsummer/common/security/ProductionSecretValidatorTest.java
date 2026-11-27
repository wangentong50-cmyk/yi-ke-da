package com.example.ykdsummer.common.security;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class ProductionSecretValidatorTest {
    @Test void databaseSecretUsesTheActualPersistenceBinding() {
        var environment=new MockEnvironment().withProperty("app.ai.enabled","false")
            .withProperty("app.ai.image-enabled","false").withProperty("app.persistence.enabled","true")
            .withProperty("app.persistence.password","fixture-only");
        assertThatCode(()->new ProductionSecretValidator(environment).validate()).doesNotThrowAnyException();
        environment.setProperty("app.persistence.password","");
        assertThatThrownBy(()->new ProductionSecretValidator(environment).validate()).hasMessageContaining("app.persistence.password");
    }

    @Test
    void enabledProductionCapabilitiesFailFastOnPlaceholders() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("app.ai.enabled", "true")
                .withProperty("app.ai.image-enabled", "false")
                .withProperty("spring.ai.openai.api-key", "not-configured");

        assertThatThrownBy(() -> new ProductionSecretValidator(environment).validate())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("spring.ai.openai.api-key");
    }

    @Test
    void disabledOptionalCapabilitiesDoNotRequireSecrets() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("app.ai.enabled", "false")
                .withProperty("app.ai.image-enabled", "false")
                .withProperty("app.ai.responses-enabled", "false")
                .withProperty("app.mcp.enabled", "false")
                .withProperty("app.persistence.enabled", "false");

        assertThatCode(() -> new ProductionSecretValidator(environment).validate()).doesNotThrowAnyException();
    }
}
