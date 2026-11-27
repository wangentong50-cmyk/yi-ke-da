package com.example.ykdsummer.common.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.*;

class ProductionRuntimePolicyTest {
    MockEnvironment valid() {
        var environment = new MockEnvironment(); environment.setActiveProfiles("prod");
        return environment.withProperty("app.production-reliability.required", "true")
            .withProperty("app.persistence.enabled", "true").withProperty("oss.image.enabled", "true")
            .withProperty("app.storefront.enabled", "true").withProperty("app.storefront.retention-enabled", "true")
            .withProperty("app.storefront.secure-cookie", "true")
            .withProperty("app.storefront.photo-processing-consent-version", "store-consent-v1")
            .withProperty("app.storefront.photo-processing-consent-notice", "fixture production processing notice")
            .withProperty("app.storefront.device-activation-token", "isolated-test-token-with-32-chars");
    }
    @ParameterizedTest @ValueSource(strings={"app.production-reliability.required", "app.persistence.enabled",
        "oss.image.enabled", "app.storefront.retention-enabled", "app.storefront.secure-cookie"})
    void missingMandatoryFeatureRejectsProduction(String property) {
        assertThatThrownBy(() -> ProductionRuntimePolicy.validate(valid().withProperty(property, "false")))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining(property);
    }
    @Test void localDevelopmentDoesNotRequireProductionInfrastructure() {
        var local = new MockEnvironment(); local.setActiveProfiles("local");
        assertThatCode(() -> ProductionRuntimePolicy.validate(local)).doesNotThrowAnyException();
    }
    @Test void completeContractIsAccepted() { assertThatCode(() -> ProductionRuntimePolicy.validate(valid())).doesNotThrowAnyException(); }
    @Test void simulationPricesCannotBeUsedInProduction() {
        assertThatThrownBy(()->ProductionRuntimePolicy.validate(valid().withProperty("app.ai.cost-ledger.enabled","true")
            .withProperty("app.ai.cost-ledger.pricing-mode","SIMULATED"))).hasMessageContaining("verified supplier pricing");
    }
    @Test void consentVersionWithoutActualNoticeCannotStartProduction() {
        assertThatThrownBy(()->ProductionRuntimePolicy.validate(valid().withProperty("app.storefront.photo-processing-consent-notice","")))
            .hasMessageContaining("photo-processing-consent-notice");
    }
    @Test void localNoticeCannotBePublishedAsProductionConsent() {
        assertThatThrownBy(() -> ProductionRuntimePolicy.validate(valid().withProperty("app.storefront.photo-processing-consent-version", "LOCAL-TEST-v2")))
            .hasMessageContaining("photo-processing-consent-version");
    }
    @Test void errorDoesNotRevealActivationToken() {
        assertThatThrownBy(() -> ProductionRuntimePolicy.validate(valid().withProperty("app.storefront.device-activation-token", "private-short-token")))
            .hasMessageContaining("device-activation-token").hasMessageNotContaining("private-short-token");
    }
}
