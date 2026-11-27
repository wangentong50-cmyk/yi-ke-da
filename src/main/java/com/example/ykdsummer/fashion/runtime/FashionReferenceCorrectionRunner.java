package com.example.ykdsummer.fashion.runtime;

import com.example.ykdsummer.fashion.application.FashionReferenceCorrectionService;
import com.example.ykdsummer.fashion.config.FashionReferenceProperties;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.event.EventListener;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.stereotype.Component;

/** Optional one-shot correction runner; it defaults to preflight-only and never auto-applies. */
@Component
@ConditionalOnProperty(prefix = "app.fashion.reference", name = "correction-enabled", havingValue = "true")
public class FashionReferenceCorrectionRunner {
    private static final Logger log = LoggerFactory.getLogger(FashionReferenceCorrectionRunner.class);
    private final FashionReferenceCorrectionService corrections;
    private final FashionReferenceProperties properties;

    public FashionReferenceCorrectionRunner(FashionReferenceCorrectionService corrections,
            FashionReferenceProperties properties) {
        this.corrections = corrections;
        this.properties = properties;
    }

    @EventListener(ApplicationReadyEvent.class)
    void runAfterStartup() {
        Path manifest = Path.of(properties.getCorrectionManifestFile());
        Path dataset = Path.of(properties.getCorrectionDatasetRoot());
        if (!properties.isCorrectionApplyEnabled()) {
            var report = corrections.preflight(manifest, dataset);
            log.info("Fashion reference correction preflight: batch={}, ready={}, targets={}, issues={}",
                    report.batch().batchCode(), report.ready(), report.targets().size(), report.issues().size());
            report.issues().stream().limit(20).forEach(issue -> log.warn("Fashion correction preflight: {}", issue));
            return;
        }
        var result = corrections.apply(manifest, dataset);
        log.info("Fashion reference correction applied: batch={}, alreadyApplied={}, targets={}",
                result.batchCode(), result.alreadyApplied(), result.targetCount());
    }
}
