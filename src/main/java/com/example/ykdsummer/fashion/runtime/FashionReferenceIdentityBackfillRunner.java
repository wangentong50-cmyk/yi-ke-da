package com.example.ykdsummer.fashion.runtime;

import com.example.ykdsummer.fashion.application.FashionReferenceIdentityBackfillService;
import com.example.ykdsummer.fashion.config.FashionReferenceProperties;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Optional one-shot identity reconciliation; disabled for normal application startup. */
@Component
@ConditionalOnProperty(prefix = "app.fashion.reference", name = "identity-backfill-enabled", havingValue = "true")
public class FashionReferenceIdentityBackfillRunner {
    private static final Logger log = LoggerFactory.getLogger(FashionReferenceIdentityBackfillRunner.class);
    private final FashionReferenceIdentityBackfillService identities;
    private final FashionReferenceProperties properties;

    public FashionReferenceIdentityBackfillRunner(FashionReferenceIdentityBackfillService identities,
            FashionReferenceProperties properties) {
        this.identities = identities;
        this.properties = properties;
    }

    @EventListener(ApplicationReadyEvent.class)
    void runAfterStartup() {
        if (properties.getCleanDatasetRoot().isBlank()) {
            throw new IllegalStateException("clean dataset root is required for identity backfill");
        }
        Path dataset = Path.of(properties.getCleanDatasetRoot());
        if (!properties.isIdentityBackfillApplyEnabled()) {
            var report = identities.preflight(dataset);
            log.info("Fashion reference identity preflight: ready={}, datasetItems={}, databaseRows={}, pendingWrites={}, issues={}",
                    report.ready(), report.datasetItems(), report.databaseRows(), report.pendingWrites(), report.issues().size());
            report.issues().stream().limit(20).forEach(issue -> log.warn("Fashion identity preflight: {}", issue));
            return;
        }
        var result = identities.apply(dataset);
        log.info("Fashion reference identity backfill applied: datasetItems={}, databaseRows={}, rowsUpdated={}, verified={}",
                result.datasetItems(), result.databaseRows(), result.rowsUpdated(), result.verified().ready());
    }
}
