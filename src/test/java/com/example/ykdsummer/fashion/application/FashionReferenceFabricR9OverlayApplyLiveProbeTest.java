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
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Transactional apply/idempotency gate for the cumulative r9 fabric overlay. */
@EnabledIfSystemProperty(named = "fashion.rag.r9.fabric.overlay.apply.live", matches = "true")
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
class FashionReferenceFabricR9OverlayApplyLiveProbeTest {
    private static final Path DEFAULT_DATASET = Path.of("D:/小红书/wet/纯净数据_20260801");
    private static final Path DEFAULT_OVERLAY = Path.of(
            "outputs/fashion-rag-v1.1-20260807/phase21-r9-fabric-targeted/"
                    + "fabric-correction-overlay-cumulative-76.json");
    private static final Path DEFAULT_OUTPUT = Path.of(
            "outputs/fashion-rag-v1.1-20260807/phase21-r9-fabric-targeted/"
                    + "fabric-overlay-r9-mysql-apply-report.json");
    private static final String DEFAULT_BATCH = "fashion-rag-v1.1-20260807-phase21-fabric-targeted-6";
    private static final Set<String> TARGETS = Set.of(
            "239_2_bottom", "263_2_bottom", "265_2_bottom",
            "268_2_bottom", "290_2_bottom", "299_2_bottom");

    @Autowired private FashionReferenceFabricBackfillService backfill;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void appliesOnlyTheSixLogicalChangesAndProvesIdempotency() throws Exception {
        Path dataset = Path.of(System.getProperty("fashion.rag.r9.fabric.dataset", DEFAULT_DATASET.toString()));
        Path overlay = Path.of(System.getProperty("fashion.rag.r9.fabric.overlay", DEFAULT_OVERLAY.toString()));
        Path output = Path.of(System.getProperty("fashion.rag.r9.fabric.overlay.apply.output",
                DEFAULT_OUTPUT.toString()));
        String batch = System.getProperty("fashion.rag.r9.fabric.batch", DEFAULT_BATCH);

        var preflight = backfill.preflight(dataset, overlay, batch);
        Set<String> logicalChangesBefore = logicalChanges(preflight.writes());
        if (!preflight.alreadyApplied()) {
            assertThat(logicalChangesBefore).containsExactlyInAnyOrderElementsOf(TARGETS);
        }
        assertThat(preflight.ready()).as(preflight.issues().toString()).isTrue();
        assertThat(preflight.sourceCount()).isEqualTo(639);
        assertThat(preflight.targetCount()).isEqualTo(639);
        int semanticJobsBefore = semanticJobCount();

        var firstApply = backfill.apply(dataset, overlay, batch);
        var verified = backfill.preflight(dataset, overlay, batch);
        var idempotentRerun = backfill.apply(dataset, overlay, batch);
        int semanticJobsAfter = semanticJobCount();

        assertThat(verified.ready()).as(verified.issues().toString()).isTrue();
        assertThat(verified.alreadyApplied()).isTrue();
        assertThat(logicalChanges(verified.writes())).isEmpty();
        assertThat(idempotentRerun.alreadyApplied()).isTrue();
        assertThat(targetStates()).hasSize(6).allSatisfy((jobId, state) -> {
            assertThat(state.thicknessCode()).as(jobId).isEqualTo("MEDIUM");
            assertThat(state.breathabilityCode()).as(jobId).isEqualTo("MEDIUM");
        });
        assertThat(databaseDistribution("thickness_code"))
                .isEqualTo(distribution(verified.writes(), BackfillWrite::thicknessCode));
        assertThat(databaseDistribution("breathability_code"))
                .isEqualTo(distribution(verified.writes(), BackfillWrite::breathabilityCode));
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_fabric_backfill_batches
                WHERE batch_code = ? AND manifest_sha256 = ? AND item_count = 639 AND status = 'VERIFIED'
                """, Integer.class, batch, verified.manifestSha256())).isEqualTo(1);
        assertThat(semanticJobsAfter).isEqualTo(semanticJobsBefore);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", "fashion-rag-v1.1-r9-fabric-apply-v1");
        result.put("capturedAt", Instant.now().toString());
        result.put("batchCode", batch);
        result.put("batchFingerprint", verified.manifestSha256());
        result.put("sourceCount", verified.sourceCount());
        result.put("targetCount", verified.targetCount());
        result.put("firstApplyAlreadyApplied", firstApply.alreadyApplied());
        result.put("logicalChangedJobsBefore", logicalChangesBefore.stream().sorted().toList());
        result.put("logicalChangedJobsAfter", List.of());
        result.put("idempotentRerun", idempotentRerun.alreadyApplied());
        result.put("targetStatesAfter", targetStates());
        result.put("thicknessDistribution", databaseDistribution("thickness_code"));
        result.put("breathabilityDistribution", databaseDistribution("breathability_code"));
        result.put("semanticJobsBefore", semanticJobsBefore);
        result.put("semanticJobsAfter", semanticJobsAfter);
        result.put("readyForShadowBuild", true);
        Files.createDirectories(output.toAbsolutePath().normalize().getParent());
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), result);
    }

    private Set<String> logicalChanges(List<BackfillWrite> writes) {
        return writes.stream().filter(write -> !same(write.current().thicknessCode(), write.thicknessCode())
                        || !same(write.current().breathabilityCode(), write.breathabilityCode()))
                .map(write -> write.current().jobId()).collect(Collectors.toSet());
    }

    private int semanticJobCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM fashion_reference_semantic_index_jobs", Integer.class);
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

    private static boolean same(String left, String right) {
        return left != null && right != null && left.equalsIgnoreCase(right);
    }

    private record State(String thicknessCode, String breathabilityCode) { }
}
