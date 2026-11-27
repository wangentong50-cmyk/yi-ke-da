package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.persistence.FashionReferenceFabricBackfillRepository.BackfillWrite;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Explicit transactional apply and idempotency probe for the approved 70-item fabric overlay. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.fabric.overlay.apply.live", matches = "true")
@SpringBootTest(properties = {
        "ilink.enabled=false",
        "app.persistence.enabled=true",
        "app.persistence.redis.enabled=false",
        "app.admin.enabled=false",
        "app.reminder.enabled=false",
        "app.fashion.reference.enabled=true",
        "app.fashion.reference.import-enabled=false",
        "app.fashion.semantic.enabled=false",
        "spring.main.web-application-type=none"
}, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class FashionReferenceFabricOverlayApplyLiveProbeTest {
    private static final Path DEFAULT_DATASET = Path.of("D:/小红书/wet/纯净数据_20260801");
    private static final Path DEFAULT_OVERLAY = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/reconciliation/"
                    + "fabric-correction-overlay-final-70.json");
    private static final Path DEFAULT_OUTPUT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/reconciliation/"
                    + "fabric-overlay-final-70-mysql-apply-report.json");
    private static final String DEFAULT_BATCH = "fashion-rag-v1.1-20260806-phase19-fabric-final-70";

    @Autowired private FashionReferenceFabricBackfillService backfill;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void appliesApprovedEffectiveFactsAndProvesIdempotency() throws Exception {
        Path dataset = Path.of(System.getProperty("fashion.rag.v11.fabric.dataset", DEFAULT_DATASET.toString()));
        Path overlay = Path.of(System.getProperty("fashion.rag.v11.fabric.overlay", DEFAULT_OVERLAY.toString()));
        Path output = Path.of(System.getProperty("fashion.rag.v11.fabric.overlay.apply.output",
                DEFAULT_OUTPUT.toString()));
        String batch = System.getProperty("fashion.rag.v11.fabric.batch", DEFAULT_BATCH);

        var preflight = backfill.preflight(dataset, overlay, batch);
        assertThat(preflight.ready()).as(preflight.issues().toString()).isTrue();
        assertThat(preflight.sourceCount()).isEqualTo(639);
        assertThat(preflight.targetCount()).isEqualTo(639);
        int semanticJobsBefore = semanticJobCount();

        var firstApply = backfill.apply(dataset, overlay, batch);
        var verified = backfill.preflight(dataset, overlay, batch);
        var idempotentRerun = backfill.apply(dataset, overlay, batch);
        int semanticJobsAfter = semanticJobCount();

        Map<String, Long> expectedThickness = distribution(verified.writes(), BackfillWrite::thicknessCode);
        Map<String, Long> expectedBreathability = distribution(verified.writes(), BackfillWrite::breathabilityCode);
        Map<String, Long> actualThickness = databaseDistribution("thickness_code");
        Map<String, Long> actualBreathability = databaseDistribution("breathability_code");

        assertThat(verified.ready()).as(verified.issues().toString()).isTrue();
        assertThat(verified.alreadyApplied()).isTrue();
        assertThat(firstApply.targetCount()).isEqualTo(639);
        assertThat(idempotentRerun.alreadyApplied()).isTrue();
        assertThat(idempotentRerun.targetCount()).isEqualTo(639);
        assertThat(actualThickness).isEqualTo(expectedThickness);
        assertThat(actualBreathability).isEqualTo(expectedBreathability).doesNotContainKey("UNKNOWN");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_garments
                WHERE thickness_code <> '' AND breathability_code <> ''
                """, Integer.class)).isEqualTo(639);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_fabric_backfill_batches
                WHERE batch_code = ? AND manifest_sha256 = ? AND item_count = 639 AND status = 'VERIFIED'
                """, Integer.class, batch, verified.manifestSha256())).isEqualTo(1);
        assertThat(semanticJobsAfter).isEqualTo(semanticJobsBefore);

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("version", "fashion-rag-v1.1-phase19-fabric-overlay-mysql-apply-v1");
        report.put("capturedAt", Instant.now().toString());
        report.put("batchCode", batch);
        report.put("batchFingerprint", verified.manifestSha256());
        report.put("sourceCount", verified.sourceCount());
        report.put("targetCount", verified.targetCount());
        report.put("firstApplyAlreadyApplied", firstApply.alreadyApplied());
        report.put("idempotentRerun", idempotentRerun.alreadyApplied());
        report.put("issues", verified.issues());
        report.put("thicknessDistribution", actualThickness);
        report.put("breathabilityDistribution", actualBreathability);
        report.put("semanticJobsBefore", semanticJobsBefore);
        report.put("semanticJobsAfter", semanticJobsAfter);
        report.put("readyForShadowBuild", true);
        Files.createDirectories(output.toAbsolutePath().normalize().getParent());
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), report);
    }

    private int semanticJobCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM fashion_reference_semantic_index_jobs", Integer.class);
    }

    private Map<String, Long> databaseDistribution(String column) {
        Map<String, Long> result = new TreeMap<>();
        jdbc.queryForList("SELECT " + column + " AS code, COUNT(*) AS count FROM fashion_reference_garments GROUP BY "
                + column).forEach(row -> result.put(row.get("code").toString(),
                ((Number) row.get("count")).longValue()));
        return result;
    }

    private Map<String, Long> distribution(List<BackfillWrite> writes, Function<BackfillWrite, String> selector) {
        return writes.stream().collect(Collectors.groupingBy(selector, TreeMap::new, Collectors.counting()));
    }
}
