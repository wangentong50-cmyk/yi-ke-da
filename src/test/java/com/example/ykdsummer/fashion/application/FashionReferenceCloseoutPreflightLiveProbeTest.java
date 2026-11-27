package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Read-only preflight for the versioned closeout correction manifest. */
@EnabledIfSystemProperty(named = "fashion.closeout.preflight.live", matches = "true")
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
class FashionReferenceCloseoutPreflightLiveProbeTest {
    @Autowired private FashionReferenceCorrectionService corrections;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void preflightsCloseoutManifestWithoutWriting() throws Exception {
        Path manifest = Path.of(System.getProperty("fashion.correction.manifest"));
        Path dataset = Path.of(System.getProperty("fashion.correction.dataset"));
        int expectedTargets = Integer.parseInt(System.getProperty("fashion.correction.expected-targets", "9"));

        var report = corrections.preflight(manifest, dataset);
        int existingBatchCount = jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_correction_batches
                WHERE batch_code = ?
                """, Integer.class, report.batch().batchCode());

        Path reportPath = Path.of(System.getProperty("fashion.correction.report",
                "outputs/fashion-rag-v1-closeout-20260805/phase1-correction-preflight.json"));
        Files.createDirectories(reportPath.getParent());
        String issues = report.issues().stream()
                .map(value -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(java.util.stream.Collectors.joining(", "));
        Files.writeString(reportPath, """
                {
                  "batchId": "%s",
                  "ready": %s,
                  "targetCount": %d,
                  "issues": [%s],
                  "alreadyApplied": %s,
                  "writesPerformed": false,
                  "existingBatchCount": %d,
                  "datasetRoot": "%s"
                }
                """.formatted(report.batch().batchCode(), report.ready(), report.targets().size(),
                issues, report.alreadyApplied(), existingBatchCount,
                dataset.toString().replace("\\", "\\\\")));

        assertThat(report.ready()).as(report.issues().toString()).isTrue();
        assertThat(report.alreadyApplied()).isFalse();
        assertThat(report.targets()).hasSize(expectedTargets);
        assertThat(existingBatchCount).isZero();
    }
}
