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

/** Explicitly enabled, read-only preflight for the approved 70-item fabric overlay. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.fabric.overlay.preflight.live", matches = "true")
@SpringBootTest(properties = {
        "ilink.enabled=false",
        "app.persistence.enabled=true",
        "app.persistence.redis.enabled=false",
        "app.admin.enabled=false",
        "app.reminder.enabled=false",
        "app.fashion.reference.enabled=true",
        "app.fashion.reference.import-enabled=false",
        "app.fashion.semantic.enabled=false",
        "spring.flyway.enabled=false",
        "spring.main.web-application-type=none"
}, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class FashionReferenceFabricOverlayPreflightLiveProbeTest {
    private static final Path DEFAULT_DATASET = Path.of("D:/小红书/wet/纯净数据_20260801");
    private static final Path DEFAULT_OVERLAY = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/reconciliation/"
                    + "fabric-correction-overlay-final-70.json");
    private static final Path DEFAULT_OUTPUT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/reconciliation/"
                    + "fabric-overlay-final-70-mysql-preflight.json");
    private static final String DEFAULT_BATCH = "fashion-rag-v1.1-20260806-phase19-fabric-final-70";

    @Autowired private FashionReferenceFabricBackfillService backfill;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void preflightsApprovedOverlayWithoutWritingMysql() throws Exception {
        Path dataset = Path.of(System.getProperty("fashion.rag.v11.fabric.dataset", DEFAULT_DATASET.toString()));
        Path overlay = Path.of(System.getProperty("fashion.rag.v11.fabric.overlay", DEFAULT_OVERLAY.toString()));
        Path output = Path.of(System.getProperty("fashion.rag.v11.fabric.overlay.preflight.output",
                DEFAULT_OUTPUT.toString()));
        String batch = System.getProperty("fashion.rag.v11.fabric.batch", DEFAULT_BATCH);

        int batchRowsBefore = batchRows(batch);
        Map<String, Long> databaseBefore = databaseSnapshot();
        var report = backfill.preflight(dataset, overlay, batch);
        int batchRowsAfter = batchRows(batch);
        Map<String, Long> databaseAfter = databaseSnapshot();

        Map<String, Map<String, Long>> effectiveDistributions = new LinkedHashMap<>();
        effectiveDistributions.put("thickness", distribution(report.writes(), BackfillWrite::thicknessCode));
        effectiveDistributions.put("breathability", distribution(report.writes(), BackfillWrite::breathabilityCode));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", "fashion-rag-v1.1-phase19-fabric-overlay-mysql-preflight-v1");
        result.put("capturedAt", Instant.now().toString());
        result.put("batchCode", batch);
        result.put("datasetRoot", dataset.toAbsolutePath().normalize().toString());
        result.put("overlayPath", overlay.toAbsolutePath().normalize().toString());
        result.put("batchFingerprint", report.manifestSha256());
        result.put("sourceCount", report.sourceCount());
        result.put("targetCount", report.targetCount());
        result.put("issues", report.issues());
        result.put("alreadyApplied", report.alreadyApplied());
        result.put("ready", report.ready());
        result.put("writesPerformed", false);
        result.put("batchRowsBefore", batchRowsBefore);
        result.put("batchRowsAfter", batchRowsAfter);
        result.put("databaseSnapshotBefore", databaseBefore);
        result.put("databaseSnapshotAfter", databaseAfter);
        result.put("effectiveDistributions", effectiveDistributions);
        Files.createDirectories(output.toAbsolutePath().normalize().getParent());
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), result);

        assertThat(report.ready()).as(report.issues().toString()).isTrue();
        assertThat(report.sourceCount()).isEqualTo(639);
        assertThat(report.targetCount()).isEqualTo(639);
        assertThat(report.issues()).isEmpty();
        assertThat(report.alreadyApplied()).isFalse();
        assertThat(batchRowsBefore).isZero();
        assertThat(batchRowsAfter).isEqualTo(batchRowsBefore);
        assertThat(databaseAfter).isEqualTo(databaseBefore);
        assertThat(effectiveDistributions.get("breathability")).doesNotContainKey("UNKNOWN");
    }

    private int batchRows(String batch) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_fabric_backfill_batches WHERE batch_code = ?
                """, Integer.class, batch);
    }

    private Map<String, Long> databaseSnapshot() {
        Map<String, Long> result = new TreeMap<>();
        jdbc.queryForList("""
                SELECT thickness_code, breathability_code, COUNT(*) AS count
                FROM fashion_reference_garments
                GROUP BY thickness_code, breathability_code
                ORDER BY thickness_code, breathability_code
                """).forEach(row -> result.put(row.get("thickness_code") + ":" + row.get("breathability_code"),
                ((Number) row.get("count")).longValue()));
        return result;
    }

    private Map<String, Long> distribution(List<BackfillWrite> writes, Function<BackfillWrite, String> selector) {
        return writes.stream().collect(Collectors.groupingBy(selector, TreeMap::new, Collectors.counting()));
    }
}
