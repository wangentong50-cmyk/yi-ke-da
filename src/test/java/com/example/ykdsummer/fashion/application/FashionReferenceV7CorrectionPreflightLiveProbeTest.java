package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Read-only preflight for the v7 DATASET-268 correction overlay. */
@EnabledIfSystemProperty(named = "fashion.phase20.v7.preflight.live", matches = "true")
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
class FashionReferenceV7CorrectionPreflightLiveProbeTest {
    @Autowired private FashionReferenceCorrectionService corrections;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void resolvesV7TargetButBlocksPendingApprovalWithoutWriting() throws Exception {
        Path manifest = Path.of(System.getProperty("fashion.correction.manifest"));
        Path dataset = Path.of(System.getProperty("fashion.correction.dataset"));
        Path reportPath = Path.of(System.getProperty("fashion.correction.report"));

        var report = corrections.preflight(manifest, dataset);
        assertThat(report.targets()).hasSize(1);
        var target = report.targets().getFirst();
        assertThat(target.correctionId()).isEqualTo("V7-CASE12-268-DENIM-MATERIAL");
        assertThat(target.itemIndex()).isEqualTo(2);
        assertThat(target.categoryCode()).isEqualTo("BOTTOM");
        assertThat(target.cutoutSha256()).isEqualTo(
                "4ba435ad20ca99dbb41fa5730c403b9db97b924b17342ce5043ff32ff4d632c9");
        assertThat(report.ready()).isFalse();
        assertThat(report.alreadyApplied()).isFalse();
        assertThat(report.issues()).contains("MANIFEST_NOT_APPROVED");
        assertThat(report.issues()).contains("ITEM_NOT_APPROVED: V7-CASE12-268-DENIM-MATERIAL");
        assertThat(report.issues()).noneMatch(issue -> issue.startsWith("DB_")
                || issue.startsWith("CLEAN_") || issue.contains("MISMATCH"));

        int existingBatchCount = jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_correction_batches
                WHERE batch_code = ?
                """, Integer.class, report.batch().batchCode());
        assertThat(existingBatchCount).isZero();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", "fashion-reference-v7-correction-preflight-v1");
        result.put("batchId", report.batch().batchCode());
        result.put("readyForApply", report.ready());
        result.put("targetCount", report.targets().size());
        result.put("issues", report.issues());
        result.put("alreadyApplied", report.alreadyApplied());
        result.put("existingBatchCount", existingBatchCount);
        result.put("writesPerformed", false);
        result.put("manifest", manifest.toString());
        result.put("datasetRoot", dataset.toString());
        Files.createDirectories(reportPath.getParent());
        new com.fasterxml.jackson.databind.ObjectMapper()
                .writerWithDefaultPrettyPrinter().writeValue(reportPath.toFile(), result);
    }
}
