package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.domain.FashionReferenceIndexJob;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Explicit live Qdrant reindex probe limited to looks touched by the closeout batch. */
@EnabledIfSystemProperty(named = "fashion.closeout.reindex.live", matches = "true")
@SpringBootTest(properties = {
        "ilink.enabled=false",
        "app.persistence.enabled=true",
        "app.persistence.redis.enabled=false",
        "app.admin.enabled=false",
        "app.reminder.enabled=false",
        "app.fashion.reference.enabled=true",
        "app.fashion.reference.import-enabled=false",
        "app.fashion.semantic.enabled=true",
        "app.fashion.semantic.dispatch-interval=1h",
        "app.fashion.reference.correction-enabled=false",
        "app.fashion.reference.correction-apply-enabled=false",
        "spring.main.web-application-type=none"
}, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class FashionReferenceCloseoutReindexLiveProbeTest {
    @Autowired private FashionReferenceIndexService indexing;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void reindexesOnlyLooksTouchedByCloseoutBatch() throws Exception {
        String batch = System.getProperty("fashion.correction.batch", "fashion-rag-v1-closeout-20260805-9");
        int expectedJobs = Integer.parseInt(System.getProperty("fashion.correction.expected-pending", "8"));
        Integer batchJobCount = jdbc.queryForObject("""
                SELECT COUNT(DISTINCT job.reference_look_id)
                FROM fashion_reference_semantic_index_jobs job
                JOIN fashion_reference_correction_items item ON item.reference_look_id = job.reference_look_id
                JOIN fashion_reference_correction_batches batch ON batch.id = item.batch_id
                WHERE batch.batch_code = ?
                """, Integer.class, batch);
        assertThat(batchJobCount).isEqualTo(expectedJobs);

        List<FashionReferenceIndexJob> pending = jdbc.query("""
                SELECT DISTINCT job.id, job.reference_look_id, job.operation, job.attempts
                FROM fashion_reference_semantic_index_jobs job
                JOIN fashion_reference_correction_items item ON item.reference_look_id = job.reference_look_id
                JOIN fashion_reference_correction_batches batch ON batch.id = item.batch_id
                WHERE batch.batch_code = ? AND job.status = 'PENDING'
                ORDER BY job.id
                """, (rs, row) -> new FashionReferenceIndexJob(rs.getLong("id"),
                rs.getLong("reference_look_id"), rs.getString("operation"), rs.getInt("attempts")), batch);

        for (FashionReferenceIndexJob job : pending) {
            int claimed = jdbc.update("""
                    UPDATE fashion_reference_semantic_index_jobs
                    SET status = 'PROCESSING', attempts = attempts + 1,
                        lease_until = ?
                    WHERE id = ? AND status = 'PENDING' AND attempts = ?
                    """, Timestamp.from(Instant.now().plus(Duration.ofMinutes(2))),
                    job.id(), job.attempts());
            assertThat(claimed).isEqualTo(1);
            indexing.execute(new FashionReferenceIndexJob(job.id(), job.referenceLookId(),
                    job.operation(), job.attempts() + 1));
        }

        int unfinished = Integer.MAX_VALUE;
        for (int attempt = 0; attempt < 120 && unfinished > 0; attempt++) {
            unfinished = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM fashion_reference_semantic_index_jobs job
                    JOIN fashion_reference_correction_items item ON item.reference_look_id = job.reference_look_id
                    JOIN fashion_reference_correction_batches batch ON batch.id = item.batch_id
                    WHERE batch.batch_code = ? AND job.status <> 'SUCCEEDED'
                    """, Integer.class, batch);
            if (unfinished > 0) Thread.sleep(250);
        }
        assertThat(unfinished).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(DISTINCT job.reference_look_id)
                FROM fashion_reference_semantic_index_jobs job
                JOIN fashion_reference_correction_items item ON item.reference_look_id = job.reference_look_id
                JOIN fashion_reference_correction_batches batch ON batch.id = item.batch_id
                WHERE batch.batch_code = ? AND job.status = 'SUCCEEDED'
                    AND job.content_hash <> '' AND job.updated_at >= batch.applied_at
                """, Integer.class, batch)).isEqualTo(expectedJobs);
    }
}
