package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Explicit single-target MySQL apply and idempotency probe for Phase 11. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.correction.apply.live", matches = "true")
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
class FashionReferencePhase11CorrectionApplyLiveProbeTest {
    private static final String JOB_ID = "203_1_top";
    private static final String BATCH = "fashion-rag-v1.1-20260805-phase11-visual-facts-3";

    @Autowired private FashionReferenceCorrectionService corrections;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void appliesSingleCorrectionAndIsIdempotent() {
        Path manifest = Path.of(System.getProperty("fashion.correction.manifest"));
        Path dataset = Path.of(System.getProperty("fashion.correction.dataset"));

        var preflight = corrections.preflight(manifest, dataset);
        assertThat(preflight.ready()).as(preflight.issues().toString()).isTrue();
        assertThat(preflight.alreadyApplied()).isFalse();
        assertThat(preflight.targets()).hasSize(1);

        var applied = corrections.apply(manifest, dataset);
        assertThat(applied.batchCode()).isEqualTo(BATCH);
        assertThat(applied.alreadyApplied()).isFalse();
        assertThat(applied.targetCount()).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_correction_batches
                WHERE batch_code = ? AND status = 'APPLIED'
                """, Integer.class, BATCH)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_correction_items item
                JOIN fashion_reference_correction_batches batch ON batch.id = item.batch_id
                WHERE batch.batch_code = ? AND item.job_id = ? AND item.status = 'APPLIED'
                """, Integer.class, BATCH, JOB_ID)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT display_name FROM fashion_reference_garments WHERE job_id = ?
                """, String.class, JOB_ID)).isEqualTo("深蓝色格纹拼接Polo衫");
        assertThat(jdbc.queryForObject("""
                SELECT color_primary FROM fashion_reference_garments WHERE job_id = ?
                """, String.class, JOB_ID)).isEqualTo("DARK_BLUE");

        var rerun = corrections.apply(manifest, dataset);
        assertThat(rerun.alreadyApplied()).isTrue();
        assertThat(rerun.targetCount()).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_correction_batches WHERE batch_code = ?
                """, Integer.class, BATCH)).isEqualTo(1);
    }
}
