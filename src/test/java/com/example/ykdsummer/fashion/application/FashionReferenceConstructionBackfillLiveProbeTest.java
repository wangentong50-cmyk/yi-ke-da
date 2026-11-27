package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.persistence.FashionReferenceConstructionBackfillRepository.BackfillWrite;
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

/** Explicit V26 migration, 639-row backfill, idempotency and no-reindex live probe. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.construction.apply.live", matches = "true")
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
class FashionReferenceConstructionBackfillLiveProbeTest {
    private static final String DEFAULT_BATCH = "fashion-rag-v1.1-construction-20260805-v1";
    @Autowired private FashionReferenceConstructionBackfillService backfill;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void migratesPreflightsAndBackfillsAllCleanGarments() throws Exception {
        Path dataset = Path.of(System.getProperty("fashion.rag.v11.construction.dataset",
                "D:/小红书/wet/纯净数据_20260801"));
        String batch = System.getProperty("fashion.rag.v11.construction.batch", DEFAULT_BATCH);
        int semanticJobsBefore = jdbc.queryForObject(
                "SELECT COUNT(*) FROM fashion_reference_semantic_index_jobs", Integer.class);

        var preflight = backfill.preflight(dataset, batch);
        assertThat(preflight.ready()).as(preflight.issues().toString()).isTrue();
        assertThat(preflight.sourceCount()).isEqualTo(639);
        assertThat(preflight.targetCount()).isEqualTo(639);

        var applied = backfill.apply(dataset, batch);
        assertThat(applied.targetCount()).isEqualTo(639);
        var verified = backfill.preflight(dataset, batch);
        assertThat(verified.ready()).as(verified.issues().toString()).isTrue();
        assertThat(verified.alreadyApplied()).isTrue();
        assertThat(backfill.apply(dataset, batch).alreadyApplied()).isTrue();

        assertThat(jdbc.queryForObject("SELECT MAX(version + 0) FROM flyway_schema_history WHERE success = 1",
                Integer.class)).isGreaterThanOrEqualTo(26);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_attribute_backfill_batches
                WHERE batch_code = ? AND status = 'VERIFIED'
                """, Integer.class, batch)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_garments
                WHERE sleeve_code <> '' AND collar_code <> '' AND closure_code <> '' AND leg_shape_code <> ''
                """, Integer.class)).isEqualTo(639);
        int semanticJobsAfter = jdbc.queryForObject(
                "SELECT COUNT(*) FROM fashion_reference_semantic_index_jobs", Integer.class);
        assertThat(semanticJobsAfter).isEqualTo(semanticJobsBefore);
        Map<String, Object> distributions = new LinkedHashMap<>();
        assertDistribution(distributions, "sleeve", verified.writes(), BackfillWrite::sleeveCode, "sleeve_code");
        assertDistribution(distributions, "collar", verified.writes(), BackfillWrite::collarCode, "collar_code");
        assertDistribution(distributions, "closure", verified.writes(), BackfillWrite::closureCode, "closure_code");
        assertDistribution(distributions, "legShape", verified.writes(), BackfillWrite::legShapeCode, "leg_shape_code");

        Map<String, Object> output = new LinkedHashMap<>();
        output.put("version", "fashion-rag-v1.1-construction-backfill-v1");
        output.put("capturedAt", Instant.now().toString());
        output.put("batchCode", batch);
        output.put("manifestSha256", verified.manifestSha256());
        output.put("sourceCount", verified.sourceCount());
        output.put("targetCount", verified.targetCount());
        output.put("issues", verified.issues());
        output.put("alreadyApplied", verified.alreadyApplied());
        output.put("semanticJobsBefore", semanticJobsBefore);
        output.put("semanticJobsAfter", semanticJobsAfter);
        output.put("attributeDistributions", distributions);
        output.put("ready", true);
        Path report = Path.of(System.getProperty("fashion.rag.v11.construction.output",
                "outputs/fashion-rag-v1.1-20260805/phase1-structured-attributes/mysql-backfill-report.json"));
        Files.createDirectories(report.getParent());
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(report.toFile(), output);
    }

    private void assertDistribution(Map<String, Object> output, String name, List<BackfillWrite> writes,
            Function<BackfillWrite, String> sourceCode, String column) {
        Map<String, Long> source = writes.stream().collect(Collectors.groupingBy(
                sourceCode, TreeMap::new, Collectors.counting()));
        Map<String, Long> database = new TreeMap<>();
        jdbc.queryForList("SELECT " + column + " AS code, COUNT(*) AS count FROM fashion_reference_garments GROUP BY "
                + column).forEach(row -> database.put(row.get("code").toString(),
                        ((Number) row.get("count")).longValue()));
        assertThat(database).as(name + " distribution").isEqualTo(source);
        output.put(name, Map.of("source", source, "mysql", database));
    }
}
