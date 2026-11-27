package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Transactional v7 correction apply, persistence verification, and idempotency probe. */
@EnabledIfSystemProperty(named = "fashion.phase20.v7.apply.live", matches = "true")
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
class FashionReferenceV7CorrectionApplyLiveProbeTest {
    private static final String JOB_ID = "268_2_bottom";
    private static final String BATCH = "fashion-rag-v1.1-phase20-v7-correction-268";

    @Autowired private FashionReferenceCorrectionService corrections;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void appliesV7CorrectionAndIsIdempotent() {
        Path manifest = Path.of(System.getProperty("fashion.correction.manifest"));
        Path dataset = Path.of(System.getProperty("fashion.correction.dataset"));

        var preflight = corrections.preflight(manifest, dataset);
        assertThat(preflight.ready()).as(preflight.issues().toString()).isTrue();
        boolean alreadyApplied = preflight.alreadyApplied();
        if (!alreadyApplied) assertThat(preflight.targets()).hasSize(1);

        var result = corrections.apply(manifest, dataset);
        assertThat(result.batchCode()).isEqualTo(BATCH);
        assertThat(result.alreadyApplied()).isEqualTo(alreadyApplied);
        assertThat(result.targetCount()).isEqualTo(alreadyApplied ? 0 : 1);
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
                SELECT COUNT(*) FROM fashion_reference_garments
                WHERE job_id = ? AND display_name = '蓝灰色牛仔工装裤'
                  AND sub_category_code = 'CARGO_PANTS'
                  AND color_primary = 'BLUE_GRAY'
                  AND JSON_CONTAINS(material_tags_json, '"DENIM"')
                """, Integer.class, JOB_ID)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_semantic_index_jobs
                WHERE reference_look_id = (
                    SELECT reference_look_id FROM fashion_reference_garments WHERE job_id = ?
                ) AND status = 'PENDING'
                """, Integer.class, JOB_ID)).isEqualTo(1);

        var rerun = corrections.apply(manifest, dataset);
        assertThat(rerun.alreadyApplied()).isTrue();
        assertThat(rerun.targetCount()).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_correction_batches WHERE batch_code = ?
                """, Integer.class, BATCH)).isEqualTo(1);
    }
}
