package com.example.ykdsummer.common.security;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Production-only fail-fast gate; local/demo profiles keep their existing optional-provider behavior. */
@Component
@Profile("prod")
public class ProductionSecretValidator implements ApplicationRunner {
    private final Environment environment;

    public ProductionSecretValidator(Environment environment) {
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) {
        validate();
    }

    void validate() {
        ProductionRuntimePolicy.validate(environment);
        List<String> missing = new ArrayList<>();
        if (enabled("app.ai.enabled", true)) {
            require("spring.ai.openai.api-key", missing);
        }
        if (enabled("app.ai.image-enabled", true)) {
            String provider = environment.getProperty("app.ai.image-provider", "openai");
            if ("dashscope".equalsIgnoreCase(provider)) {
                if (!present(environment.getProperty("app.ai.dashscope-image-api-key"))
                        && !present(environment.getProperty("spring.ai.openai.api-key"))) {
                    missing.add("app.ai.dashscope-image-api-key or spring.ai.openai.api-key");
                }
            } else {
                require("openai.image.api-key", missing);
            }
        }
        if (enabled("app.ai.responses-enabled", false)) {
            require("app.ai.responses.api-key", missing);
        }
        if (enabled("app.mcp.enabled", false)) {
            require("app.mcp.base-url", missing);
        }
        if (enabled("app.persistence.enabled", false)) {
            require("app.persistence.password", missing);
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Production secrets/configuration missing: " + String.join(", ", missing));
        }
    }

    private boolean enabled(String key, boolean fallback) {
        return environment.getProperty(key, Boolean.class, fallback);
    }

    private void require(String key, List<String> missing) {
        if (!present(environment.getProperty(key))) missing.add(key);
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank()
                && !"not-configured".equalsIgnoreCase(value.strip())
                && !value.toLowerCase(java.util.Locale.ROOT).contains("replace-with");
    }
}
