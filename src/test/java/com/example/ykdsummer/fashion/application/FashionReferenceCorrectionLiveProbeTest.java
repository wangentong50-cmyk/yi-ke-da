package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.domain.FashionReferenceIndexJob;
import com.example.ykdsummer.fashion.persistence.FashionReferenceRepository;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Explicit live probe for the first approved correction batch and local reindex.
 * It is skipped unless the caller supplies -Dfashion.correction.live=true.
 */
@EnabledIfSystemProperty(named = "fashion.correction.live", matches = "true")
@SpringBootTest(properties = {
        "ilink.enabled=false",
        "app.persistence.enabled=true",
        "app.persistence.redis.enabled=false",
        "app.admin.enabled=false",
        "app.fashion.semantic.enabled=true",
        "app.fashion.reference.enabled=true",
        "app.fashion.reference.import-enabled=false",
        "app.fashion.reference.correction-enabled=false",
        "app.fashion.semantic.dispatch-interval=1h"
}, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class FashionReferenceCorrectionLiveProbeTest {
    private static final String BATCH = "fashion-label-verification-20260803-high-confidence-4";
    private static final Path MANIFEST = Path.of(
            "D:/YKD-summer-integration/docs/features/fashion-corrections/20260803-high-confidence-4.json");
    private static final Path DATASET = Path.of("D:/小红书/wet/纯净数据_20260801");

    @Autowired private FashionReferenceCorrectionService corrections;
    @Autowired private FashionReferenceRepository references;
    @Autowired private FashionReferenceIndexService indexing;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void appliesApprovedCorrectionsAndReindexesAffectedLooks() {
        var preflight = corrections.preflight(MANIFEST, DATASET);
        assertThat(preflight.ready()).as(preflight.issues().toString()).isTrue();
        if (!preflight.alreadyApplied()) assertThat(preflight.targets()).hasSize(4);

        var result = corrections.apply(MANIFEST, DATASET);
        assertThat(result.batchCode()).isEqualTo(BATCH);
        assertThat(result.alreadyApplied()).isEqualTo(preflight.alreadyApplied());
        if (!preflight.alreadyApplied()) assertThat(result.targetCount()).isEqualTo(4);

        var rerun = corrections.apply(MANIFEST, DATASET);
        assertThat(rerun.alreadyApplied()).isTrue();

        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_correction_batches
                WHERE batch_code = ? AND status = 'APPLIED'
                """, Integer.class, BATCH)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_correction_items item
                JOIN fashion_reference_correction_batches batch ON batch.id = item.batch_id
                WHERE batch.batch_code = ? AND item.status = 'APPLIED'
                """, Integer.class, BATCH)).isEqualTo(4);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_garments
                WHERE sub_category_code = 'JEANS' AND material_tags_json LIKE '%DENIM%'
                    AND job_id IN ('055_2_bottom', '066_2_bottom')
                """, Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_garments
                WHERE sub_category_code = 'DENIM_SHORTS' AND material_tags_json LIKE '%DENIM%'
                    AND job_id = '028_2_bottom'
                """, Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_garments
                WHERE sub_category_code = 'TROUSERS' AND job_id = '003_2_bottom'
                """, Integer.class)).isEqualTo(1);

        List<FashionReferenceIndexJob> pending = references.claimPendingIndexJobs(
                20, Duration.ofMinutes(2), 5);
        pending.forEach(indexing::execute);

        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_semantic_index_jobs job
                JOIN fashion_reference_correction_items item ON item.reference_look_id = job.reference_look_id
                JOIN fashion_reference_correction_batches batch ON batch.id = item.batch_id
                WHERE batch.batch_code = ? AND job.status <> 'SUCCEEDED'
                """, Integer.class, BATCH)).isZero();
    }
}
