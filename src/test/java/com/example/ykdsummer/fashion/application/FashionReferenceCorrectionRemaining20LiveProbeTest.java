package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Read-only live preflight for the remaining approved visual-review corrections. */
@EnabledIfSystemProperty(named = "fashion.correction.remaining20.live", matches = "true")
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
class FashionReferenceCorrectionRemaining20LiveProbeTest {
    private static final Path DEFAULT_MANIFEST = Path.of(
            "D:/YKD-summer-integration/outputs/fashion-correction-audit-20260803/fashion-correction-approved-remaining-20-20260804.json");
    private static final Path DEFAULT_DATASET = Path.of("D:/小红书/wet/纯净数据_20260801");

    @Autowired private FashionReferenceCorrectionService corrections;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void preflightsRemainingApprovedCorrectionsWithoutWriting() {
        Path manifest = Path.of(System.getProperty("fashion.correction.manifest", DEFAULT_MANIFEST.toString()));
        Path dataset = Path.of(System.getProperty("fashion.correction.dataset", DEFAULT_DATASET.toString()));

        var report = corrections.preflight(manifest, dataset);
        System.out.println("CORRECTION_REMAINING20_PREFLIGHT=" + report);
        assertThat(report.ready()).as(report.issues().toString()).isTrue();
        assertThat(report.alreadyApplied()).isFalse();
        assertThat(report.targets()).hasSize(20);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fashion_reference_correction_batches "
                + "WHERE batch_code = ?", Integer.class,
                "fashion-visual-review-20260804-approved-remaining-20")).isZero();
    }
}
