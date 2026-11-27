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

/** Applies the approved remaining corrections, checks idempotency and drains their local index jobs. */
@EnabledIfSystemProperty(named = "fashion.correction.remaining20.apply.live", matches = "true")
@SpringBootTest(properties = {
        "ilink.enabled=false",
        "app.persistence.enabled=true",
        "app.persistence.redis.enabled=false",
        "app.admin.enabled=false",
        "app.reminder.enabled=false",
        "app.fashion.reference.enabled=true",
        "app.fashion.semantic.enabled=true",
        "app.fashion.reference.correction-enabled=false",
        "app.fashion.reference.correction-apply-enabled=false",
        "spring.main.web-application-type=none"
}, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class FashionReferenceCorrectionRemaining20ApplyLiveProbeTest {
    private static final String BATCH = "fashion-visual-review-20260804-approved-remaining-20";
    private static final Path DEFAULT_MANIFEST = Path.of(
            "D:/YKD-summer-integration/outputs/fashion-correction-audit-20260803/fashion-correction-approved-remaining-20-20260804.json");
    private static final Path DEFAULT_DATASET = Path.of("D:/小红书/wet/纯净数据_20260801");

    @Autowired private FashionReferenceCorrectionService corrections;
    @Autowired private FashionReferenceRepository references;
    @Autowired private FashionReferenceIndexService indexing;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void appliesRemainingCorrectionsAndIndexesAffectedLooks() {
        Path manifest = Path.of(System.getProperty("fashion.correction.manifest", DEFAULT_MANIFEST.toString()));
        Path dataset = Path.of(System.getProperty("fashion.correction.dataset", DEFAULT_DATASET.toString()));

        var preflight = corrections.preflight(manifest, dataset);
        assertThat(preflight.ready()).as(preflight.issues().toString()).isTrue();
        boolean alreadyApplied = preflight.alreadyApplied();
        var result = corrections.apply(manifest, dataset);
        assertThat(result.batchCode()).isEqualTo(BATCH);
        assertThat(result.alreadyApplied()).isEqualTo(alreadyApplied);
        assertThat(result.targetCount()).isEqualTo(alreadyApplied ? 0 : 20);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fashion_reference_correction_batches "
                + "WHERE batch_code = ? AND status = 'APPLIED'", Integer.class, BATCH)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fashion_reference_correction_items item "
                + "JOIN fashion_reference_correction_batches batch ON batch.id = item.batch_id "
                + "WHERE batch.batch_code = ? AND item.status = 'APPLIED'", Integer.class, BATCH)).isEqualTo(20);

        List<FashionReferenceIndexJob> jobs = references.claimPendingIndexJobs(50, Duration.ofMinutes(2), 5);
        jobs.forEach(indexing::execute);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fashion_reference_semantic_index_jobs job "
                + "JOIN fashion_reference_correction_items item ON item.reference_look_id = job.reference_look_id "
                + "JOIN fashion_reference_correction_batches batch ON batch.id = item.batch_id "
                + "WHERE batch.batch_code = ? AND job.status <> 'SUCCEEDED'", Integer.class, BATCH)).isZero();
        assertThat(corrections.apply(manifest, dataset).alreadyApplied()).isTrue();
    }
}
