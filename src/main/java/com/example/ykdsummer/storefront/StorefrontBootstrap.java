package com.example.ykdsummer.storefront;

import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "app.storefront", name = "enabled", havingValue = "true")
public class StorefrontBootstrap implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(StorefrontBootstrap.class);
    private final StorefrontProperties properties;
    private final StorefrontIdentityRepository repository;
    private final boolean persistenceEnabled;
    private final boolean productionReliability;
    private final StorefrontTurnStore turns;
    private final StorefrontPhotoDraftService drafts;

    public StorefrontBootstrap(StorefrontProperties properties,
                               ObjectProvider<StorefrontIdentityRepository> repository,
                               StorefrontTurnStore turns,
                               StorefrontPhotoDraftService drafts,
                               @Value("${app.persistence.enabled:false}") boolean persistenceEnabled,
                               @Value("${app.production-reliability.required:false}") boolean productionReliability) {
        this.properties = properties;
        this.repository = repository.getIfAvailable();
        this.turns = turns;
        this.drafts = drafts;
        this.persistenceEnabled = persistenceEnabled;
        this.productionReliability = productionReliability;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!persistenceEnabled || repository == null) {
            throw new IllegalStateException("app.storefront.enabled=true requires app.persistence.enabled=true");
        }
        String token = properties.getDeviceActivationToken();
        boolean validToken = token != null && token.length() >= 32;
        if (!validToken && productionReliability) {
            throw new IllegalStateException("app.storefront.device-activation-token must contain at least 32 characters");
        }
        try {
            UUID.fromString(properties.getDeviceId());
        } catch (IllegalArgumentException invalid) {
            throw new IllegalStateException("app.storefront.device-id must be a UUID", invalid);
        }
        if (productionReliability && !properties.isSecureCookie()) {
            throw new IllegalStateException("Production storefront sessions require app.storefront.secure-cookie=true");
        }
        if (productionReliability && !properties.isRetentionEnabled()) {
            throw new IllegalStateException("Production storefront requires automatic media and timeline retention cleanup");
        }
        if (productionReliability && (properties.getPhotoProcessingConsentVersion().startsWith("LOCAL-TEST")
                || properties.getPhotoProcessingConsentNotice().isBlank()
                || properties.getPhotoProcessingConsentNotice().startsWith("本机测试说明："))) {
            throw new IllegalStateException("Production storefront requires an operator-reviewed photo-processing consent notice and version");
        }
        if (productionReliability && ("default-store".equals(properties.getStoreCode())
                || "00000000-0000-0000-0000-000000000001".equals(properties.getDeviceId()))) {
            throw new IllegalStateException("Production storefront requires explicit store-code and device-id");
        }
        if (validToken) {
            repository.provisionDevice(properties.getStoreCode(), properties.getStoreName(), properties.getDeviceId(),
                    properties.getDeviceCode(), properties.getDeviceName(), StorefrontIdentityService.hash(token),
                    Instant.now());
        } else if (repository.activeDeviceById(properties.getDeviceId()).isEmpty()) {
            throw new IllegalStateException("A local storefront device must be provisioned before activation token is omitted");
        } else {
            log.info("Storefront reusing pre-provisioned local device; activation token was not replaced");
        }
        turns.markStaleUnknown(Instant.now());
        drafts.reconcileStale();
    }
}
