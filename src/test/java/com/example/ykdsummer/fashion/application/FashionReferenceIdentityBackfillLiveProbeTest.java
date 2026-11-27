package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Explicit live probe for the one-shot identity backfill. It is skipped unless
 * the caller supplies -Dfashion.identity.backfill.live=true.
 */
@EnabledIfSystemProperty(named = "fashion.identity.backfill.live", matches = "true")
@SpringBootTest(properties = {
        "ilink.enabled=false",
        "app.persistence.enabled=true",
        "app.persistence.redis.enabled=false",
        "app.admin.enabled=false",
        "app.fashion.semantic.enabled=false",
        "app.fashion.reference.enabled=false",
        "app.fashion.reference.import-enabled=false"
}, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class FashionReferenceIdentityBackfillLiveProbeTest {
    @Autowired private FashionReferenceIdentityBackfillService identities;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void preflightsAndBackfillsTheRealCleanDataset() {
        Path dataset = Path.of(System.getProperty("fashion.identity.dataset",
                "D:/小红书/wet/纯净数据_20260801"));
        var preflight = identities.preflight(dataset);
        assertThat(preflight.ready()).as(preflight.issues().toString()).isTrue();
        assertThat(preflight.datasetItems()).isEqualTo(639);
        assertThat(preflight.databaseRows()).isEqualTo(639);

        var result = identities.apply(dataset);

        assertThat(result.rowsUpdated()).isGreaterThanOrEqualTo(0);
        assertThat(result.verified().ready()).as(result.verified().issues().toString()).isTrue();
        assertThat(result.verified().pendingWrites()).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_garments
                WHERE cutout_status = 'READY' AND (job_id IS NULL OR job_id = '')
                """, Integer.class)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_garments
                WHERE cutout_status = 'READY' AND source_number = ''
                """, Integer.class)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_garments
                WHERE cutout_status = 'READY' AND annotation_audit_json IS NULL
                """, Integer.class)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(DISTINCT cutout_sha256) FROM fashion_reference_garments
                WHERE cutout_status = 'READY'
                """, Integer.class)).isEqualTo(639);
    }
}
