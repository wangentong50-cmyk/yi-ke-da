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
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Read-only identity and exact-delta gate for the cumulative r9 fabric overlay. */
@EnabledIfSystemProperty(named = "fashion.rag.r9.fabric.overlay.preflight.live", matches = "true")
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
class FashionReferenceFabricR9OverlayPreflightLiveProbeTest {
    private static final Path DEFAULT_DATASET = Path.of("D:/小红书/wet/纯净数据_20260801");
    private static final Path DEFAULT_OVERLAY = Path.of(
            "outputs/fashion-rag-v1.1-20260807/phase21-r9-fabric-targeted/"
                    + "fabric-correction-overlay-cumulative-76.json");
    private static final Path DEFAULT_OUTPUT = Path.of(
            "outputs/fashion-rag-v1.1-20260807/phase21-r9-fabric-targeted/"
                    + "fabric-overlay-r9-mysql-preflight.json");
    private static final String DEFAULT_BATCH = "fashion-rag-v1.1-20260807-phase21-fabric-targeted-6";
    private static final Set<String> TARGETS = Set.of(
            "239_2_bottom", "263_2_bottom", "265_2_bottom",
            "268_2_bottom", "290_2_bottom", "299_2_bottom");

    @Autowired private FashionReferenceFabricBackfillService backfill;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void preflightsCumulativeOverlayWithExactlySixLogicalChangesAndNoWrites() throws Exception {
        Path dataset = Path.of(System.getProperty("fashion.rag.r9.fabric.dataset", DEFAULT_DATASET.toString()));
        Path overlay = Path.of(System.getProperty("fashion.rag.r9.fabric.overlay", DEFAULT_OVERLAY.toString()));
        Path output = Path.of(System.getProperty("fashion.rag.r9.fabric.overlay.preflight.output",
                DEFAULT_OUTPUT.toString()));
        String batch = System.getProperty("fashion.rag.r9.fabric.batch", DEFAULT_BATCH);

        int batchRowsBefore = batchRows(batch);
        Map<String, State> targetsBefore = targetStates();
        Map<String, Long> distributionBefore = distribution();
        var report = backfill.preflight(dataset, overlay, batch);
        int batchRowsAfter = batchRows(batch);
        Map<String, State> targetsAfter = targetStates();
        Map<String, Long> distributionAfter = distribution();
        Set<String> changedJobs = logicalChanges(report.writes());

        assertThat(report.ready()).as(report.issues().toString()).isTrue();
        assertThat(report.sourceCount()).isEqualTo(639);
        assertThat(report.targetCount()).isEqualTo(639);
        assertThat(report.issues()).isEmpty();
        assertThat(report.alreadyApplied()).isFalse();
        assertThat(changedJobs).containsExactlyInAnyOrderElementsOf(TARGETS);
        assertThat(targetsBefore).hasSize(6).allSatisfy((jobId, state) -> {
            assertThat(state.thicknessCode()).as(jobId).isEqualTo("LIGHT");
            assertThat(state.breathabilityCode()).as(jobId).isEqualTo("MEDIUM");
        });
        assertThat(batchRowsAfter).isEqualTo(batchRowsBefore).isZero();
        assertThat(targetsAfter).isEqualTo(targetsBefore);
        assertThat(distributionAfter).isEqualTo(distributionBefore);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", "fashion-rag-v1.1-r9-fabric-preflight-v1");
        result.put("capturedAt", Instant.now().toString());
        result.put("batchCode", batch);
        result.put("batchFingerprint", report.manifestSha256());
        result.put("sourceCount", report.sourceCount());
        result.put("targetCount", report.targetCount());
        result.put("issues", report.issues());
        result.put("alreadyApplied", report.alreadyApplied());
        result.put("logicalChangedJobs", changedJobs.stream().sorted().toList());
        result.put("targetStatesBefore", targetsBefore);
        result.put("writesPerformed", false);
        Files.createDirectories(output.toAbsolutePath().normalize().getParent());
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), result);
    }

    private Set<String> logicalChanges(List<BackfillWrite> writes) {
        return writes.stream().filter(write -> !same(write.current().thicknessCode(), write.thicknessCode())
                        || !same(write.current().breathabilityCode(), write.breathabilityCode()))
                .map(write -> write.current().jobId()).collect(Collectors.toSet());
    }

    private int batchRows(String batch) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM fashion_reference_fabric_backfill_batches WHERE batch_code = ?",
                Integer.class, batch);
    }

    private Map<String, State> targetStates() {
        Map<String, State> result = new TreeMap<>();
        jdbc.queryForList("""
                SELECT job_id, thickness_code, breathability_code
                FROM fashion_reference_garments WHERE job_id IN (?, ?, ?, ?, ?, ?)
                """, TARGETS.stream().sorted().toArray()).forEach(row ->
                result.put(row.get("job_id").toString(), new State(
                        row.get("thickness_code").toString(), row.get("breathability_code").toString())));
        return result;
    }

    private Map<String, Long> distribution() {
        Map<String, Long> result = new TreeMap<>();
        jdbc.queryForList("""
                SELECT thickness_code, breathability_code, COUNT(*) AS count
                FROM fashion_reference_garments GROUP BY thickness_code, breathability_code
                """).forEach(row -> result.put(row.get("thickness_code") + ":" + row.get("breathability_code"),
                ((Number) row.get("count")).longValue()));
        return result;
    }

    private static boolean same(String left, String right) {
        return left != null && right != null && left.equalsIgnoreCase(right);
    }

    private record State(String thicknessCode, String breathabilityCode) { }
}
