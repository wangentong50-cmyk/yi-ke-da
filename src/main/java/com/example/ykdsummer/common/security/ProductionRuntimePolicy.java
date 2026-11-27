package com.example.ykdsummer.common.security;

import java.util.ArrayList;
import java.util.List;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/** One fail-closed contract shared by early dependency verification and secret validation. */
public final class ProductionRuntimePolicy {
    private ProductionRuntimePolicy() { }

    public static void validate(Environment environment) {
        if (environment == null || !environment.acceptsProfiles(Profiles.of("prod"))) return;
        List<String> invalid = new ArrayList<>();
        enabled(environment, "app.production-reliability.required", invalid);
        enabled(environment, "app.persistence.enabled", invalid);
        enabled(environment, "oss.image.enabled", invalid);
        if (environment.getProperty("app.storefront.enabled", Boolean.class, false)) {
            enabled(environment, "app.storefront.retention-enabled", invalid);
            enabled(environment, "app.storefront.secure-cookie", invalid);
            String consent = environment.getProperty("app.storefront.photo-processing-consent-version", "");
            if (consent.isBlank() || consent.startsWith("LOCAL-TEST"))
                invalid.add("app.storefront.photo-processing-consent-version (production notice required)");
            String notice=environment.getProperty("app.storefront.photo-processing-consent-notice","");
            if(notice.isBlank() || notice.contains("${") || notice.contains("replace-with"))
                invalid.add("app.storefront.photo-processing-consent-notice");
            String token = environment.getProperty("app.storefront.device-activation-token", "");
            if (token.length() < 24 || token.toLowerCase(java.util.Locale.ROOT).contains("replace-with"))
                invalid.add("app.storefront.device-activation-token (minimum 24 characters)");
        }
        if (environment.getProperty("app.local-chat.enabled", Boolean.class, false)) {
            enabled(environment, "app.local-chat.session-persistence-required", invalid);
            enabled(environment, "app.local-chat.secure-cookie", invalid);
        }
        if(environment.getProperty("app.ai.cost-ledger.enabled",Boolean.class,false)
                &&!"VERIFIED".equals(environment.getProperty("app.ai.cost-ledger.pricing-mode","VERIFIED")))
            invalid.add("app.ai.cost-ledger.pricing-mode (verified supplier pricing required in prod)");
        if (!invalid.isEmpty())
            throw new IllegalStateException("Production runtime contract rejected: " + String.join(", ", invalid));
    }

    private static void enabled(Environment environment, String property, List<String> invalid) {
        if (!environment.getProperty(property, Boolean.class, false)) invalid.add(property);
    }
}
