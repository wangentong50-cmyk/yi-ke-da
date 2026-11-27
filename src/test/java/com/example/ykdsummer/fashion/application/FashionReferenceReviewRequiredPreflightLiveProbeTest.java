package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Confirms review-required facts resolve safely but remain blocked from correction apply. */
@EnabledIfSystemProperty(named = "fashion.phase19.review.preflight.live", matches = "true")
@SpringBootTest(properties = {
        "ilink.enabled=false",
        "app.persistence.enabled=true",
        "app.persistence.redis.enabled=false",
        "app.admin.enabled=false",
        "app.reminder.enabled=false",
        "app.fashion.reference.enabled=true",
        "app.fashion.reference.import-enabled=false",
        "app.fashion.semantic.enabled=false",
        "app.fashion.reference.correction-enabled=false",
        "app.fashion.reference.correction-apply-enabled=false",
        "spring.main.web-application-type=none"
}, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class FashionReferenceReviewRequiredPreflightLiveProbeTest {
    @Autowired private FashionReferenceCorrectionService corrections;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void resolvesCurrentTargetButKeepsUnapprovedCorrectionBlocked() throws Exception {
        Path manifest = Path.of(System.getProperty("fashion.correction.manifest"));
        Path dataset = Path.of(System.getProperty("fashion.correction.dataset"));
        Path output = Path.of(System.getProperty("fashion.correction.report"));

        var report = corrections.preflight(manifest, dataset);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", "fashion-reference-review-required-preflight-v1");
        result.put("generatedAt", Instant.now().toString());
        result.put("batchId", report.batch().batchCode());
        result.put("readyForApply", report.ready());
        result.put("identityAndCurrentTargetResolved", report.targets().size() == 1);
        result.put("targetCount", report.targets().size());
        result.put("issues", report.issues());
        result.put("writesPerformed", false);
        Files.createDirectories(output.getParent());
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), result);

        assertThat(report.ready()).isFalse();
        assertThat(report.targets()).hasSize(1);
        assertThat(report.issues()).contains("MANIFEST_NOT_APPROVED");
        assertThat(report.issues()).anyMatch(issue -> issue.startsWith("ITEM_NOT_APPROVED"));
        assertThat(report.issues()).anyMatch(issue -> issue.startsWith("ITEM_NOT_HIGH_CONFIDENCE"));
        assertThat(report.issues()).noneMatch(issue -> issue.startsWith("DB_")
                || issue.startsWith("CLEAN_") || issue.contains("MISMATCH"));
    }
}
