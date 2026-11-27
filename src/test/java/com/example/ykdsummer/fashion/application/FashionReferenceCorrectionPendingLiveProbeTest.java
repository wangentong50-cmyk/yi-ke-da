package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Read-only live preflight for the user-approved visual-review correction batch. */
@EnabledIfSystemProperty(named = "fashion.correction.pending.live", matches = "true")
@SpringBootTest(properties = {
        "ilink.enabled=false",
        "app.persistence.enabled=true",
        "app.persistence.redis.enabled=false",
        "app.admin.enabled=false",
        "app.fashion.reference.enabled=true",
        "app.fashion.semantic.enabled=false",
        "app.fashion.reference.correction-enabled=false",
        "app.fashion.reference.correction-apply-enabled=false",
        "spring.main.web-application-type=none"
}, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class FashionReferenceCorrectionPendingLiveProbeTest {
    private static final String BATCH = "fashion-visual-review-20260804-approved-6";

    @Autowired private FashionReferenceCorrectionService corrections;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void preflightsApprovedSixWithoutWriting() throws Exception {
        Path manifest = Path.of(System.getProperty("fashion.correction.manifest"));
        Path dataset = Path.of(System.getProperty("fashion.correction.dataset"));

        var report = corrections.preflight(manifest, dataset);
        assertThat(report.ready()).as(report.issues().toString()).isTrue();
        assertThat(report.alreadyApplied()).isFalse();
        assertThat(report.targets()).hasSize(6);
        List<Map<String, Object>> targets = jdbc.queryForList("""
                SELECT job_id, item_index, sub_category_code, color_primary, display_name, material_tags_json
                FROM fashion_reference_garments
                WHERE job_id IN ('215_2_bottom', '124_2_bottom', '218_3_bottom', '195_2_bottom', '190_2_bottom', '183_2_bottom')
                ORDER BY job_id
                """);
        System.out.println("CORRECTION_TARGETS=" + targets);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_correction_batches
                WHERE batch_code = ?
                """, Integer.class, BATCH)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_correction_batches
                WHERE batch_code = ?
                """, Integer.class, BATCH)).isZero();
        Path reportPath = Path.of(System.getProperty("fashion.correction.report",
                "outputs/fashion-correction-audit-20260803/fashion-correction-preflight-20260804.json"));
        Files.createDirectories(reportPath.getParent());
        Files.writeString(reportPath, """
                {
                  "batchId": "fashion-visual-review-20260804-approved-6",
                  "ready": true,
                  "targetCount": 6,
                  "issues": [],
                  "alreadyApplied": false,
                  "writesPerformed": false,
                  "datasetRoot": "D:/小红书/wet/纯净数据_20260801"
                }
                """);
    }
}
