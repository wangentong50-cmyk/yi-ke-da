package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.application.FashionReferenceEffectiveFactReplay.AppliedCorrection;
import com.example.ykdsummer.fashion.application.FashionReferenceEffectiveFactReplay.EffectiveFact;
import com.example.ykdsummer.fashion.application.FashionReferenceEffectiveFactReplay.FactValues;
import com.example.ykdsummer.fashion.application.FashionReferenceEffectiveFactReplay.ParsedAuditValues;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Read-only reconciliation of clean facts, applied correction audit, and current MySQL facts. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.phase19.effective.live", matches = "true")
class FashionReferenceEffectiveFactLiveProbeTest {
    private static final Path DEFAULT_PROPERTIES = Path.of("src/main/resources/application-local.properties");
    private static final Path DEFAULT_DATASET = Path.of("D:/小红书/wet/纯净数据_20260801");
    private static final Path DEFAULT_OUTPUT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-effective-facts");
    private static final int EXPECTED_FACTS = 639;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void exportsEffectiveFactsAndProvesTheyMatchCurrentMysqlWithoutWriting() throws Exception {
        Path propertiesFile = Path.of(System.getProperty("fashion.rag.v11.phase19.db.properties",
                DEFAULT_PROPERTIES.toString()));
        Path datasetRoot = Path.of(System.getProperty("fashion.rag.v11.phase19.dataset",
                DEFAULT_DATASET.toString()));
        Path output = Path.of(System.getProperty("fashion.rag.v11.phase19.output",
                DEFAULT_OUTPUT.toString()));
        Files.createDirectories(output);

        CleanFashionDatasetAdapter.PreflightReport clean = new CleanFashionDatasetAdapter(objectMapper)
                .preflight(datasetRoot);
        List<EffectiveFact> baseFacts = clean.items().stream()
                .map(FashionReferenceEffectiveFactReplay::fromCleanAsset).toList();

        Properties properties = loadProperties(propertiesFile);
        List<AppliedCorrection> corrections;
        List<EffectiveFact> mysqlFacts;
        try (Connection connection = DriverManager.getConnection(required(properties, "app.persistence.jdbc-url"),
                required(properties, "app.persistence.username"), properties.getProperty("app.persistence.password", ""))) {
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            corrections = readCorrections(connection);
            mysqlFacts = readMysqlFacts(connection);
            connection.rollback();
        }

        FashionReferenceEffectiveFactReplay.ReplayReport replay = new FashionReferenceEffectiveFactReplay()
                .replay(baseFacts, corrections, EXPECTED_FACTS);
        List<Map<String, Object>> mysqlMismatches = compare(replay.facts(), mysqlFacts);
        boolean ready = clean.ready() && clean.items().size() == EXPECTED_FACTS
                && replay.ready() && mysqlMismatches.isEmpty() && mysqlFacts.size() == EXPECTED_FACTS;

        Map<String, Object> factsOutput = new LinkedHashMap<>();
        factsOutput.put("version", "fashion-reference-effective-facts-v1");
        factsOutput.put("generatedAt", Instant.now().toString());
        factsOutput.put("datasetRoot", datasetRoot.toAbsolutePath().normalize().toString());
        factsOutput.put("factCount", replay.facts().size());
        factsOutput.put("facts", replay.facts());
        write(output.resolve("effective-fashion-facts-639.json"), factsOutput);

        Map<String, Object> registryOutput = new LinkedHashMap<>();
        registryOutput.put("version", "fashion-reference-applied-correction-registry-v1");
        registryOutput.put("generatedAt", Instant.now().toString());
        registryOutput.put("correctionCount", replay.appliedCorrections().size());
        registryOutput.put("batches", batchRegistry(replay.appliedCorrections()));
        registryOutput.put("corrections", replay.appliedCorrections());
        write(output.resolve("applied-correction-registry.json"), registryOutput);

        Map<String, Object> preflight = new LinkedHashMap<>();
        preflight.put("version", "fashion-reference-effective-fact-preflight-v1");
        preflight.put("generatedAt", Instant.now().toString());
        preflight.put("ready", ready);
        preflight.put("writesPerformed", false);
        preflight.put("cleanDatasetReady", clean.ready());
        preflight.put("cleanFactCount", clean.items().size());
        preflight.put("cleanIssues", clean.issues());
        preflight.put("auditCorrectionCount", corrections.size());
        preflight.put("appliedCorrectionCount", replay.appliedCorrections().size());
        preflight.put("effectiveFactCount", replay.facts().size());
        preflight.put("mysqlFactCount", mysqlFacts.size());
        preflight.put("chainIssues", replay.issues());
        preflight.put("mysqlMismatchCount", mysqlMismatches.size());
        preflight.put("mysqlMismatches", mysqlMismatches);
        write(output.resolve("effective-fact-preflight.json"), preflight);

        assertThat(clean.ready()).as(clean.issues().toString()).isTrue();
        assertThat(clean.items()).hasSize(EXPECTED_FACTS);
        assertThat(replay.issues()).isEmpty();
        assertThat(replay.facts()).hasSize(EXPECTED_FACTS);
        assertThat(mysqlFacts).hasSize(EXPECTED_FACTS);
        assertThat(mysqlMismatches).isEmpty();
        assertThat(ready).isTrue();
    }

    private List<AppliedCorrection> readCorrections(Connection connection) throws Exception {
        List<AppliedCorrection> rows = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery("""
                SELECT b.id AS batch_id, b.batch_code, b.status AS batch_status,
                    i.id AS item_id, i.correction_id, i.status AS item_status,
                    i.job_id, i.item_index, i.category_code, i.cutout_sha256,
                    i.old_values_json, i.new_values_json, i.applied_at
                FROM fashion_reference_correction_batches b
                JOIN fashion_reference_correction_items i ON i.batch_id = b.id
                WHERE b.status IN ('APPLIED', 'VERIFIED')
                  AND i.status IN ('APPLIED', 'VERIFIED')
                ORDER BY b.id, i.id
                """)) {
            while (result.next()) {
                JsonNode oldNode = objectMapper.readTree(result.getString("old_values_json"));
                JsonNode newNode = objectMapper.readTree(result.getString("new_values_json"));
                ParsedAuditValues values = FashionReferenceEffectiveFactReplay.auditValuesFrom(oldNode, newNode);
                rows.add(new AppliedCorrection(result.getLong("batch_id"), result.getString("batch_code"),
                        result.getString("batch_status"), result.getLong("item_id"),
                        result.getString("correction_id"), result.getString("item_status"),
                        result.getString("job_id"), result.getInt("item_index"),
                        result.getString("category_code"), result.getString("cutout_sha256"),
                        values.oldValues(), values.newValues(), values.trackedFields(),
                        String.valueOf(result.getObject("applied_at"))));
            }
        }
        return rows;
    }

    private List<EffectiveFact> readMysqlFacts(Connection connection) throws Exception {
        List<EffectiveFact> rows = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery("""
                SELECT job_id, source_number, item_index, category_code, cutout_sha256,
                    display_name, sub_category_code, color_primary, fit_code, pattern_code,
                    silhouette_code, length_code, sleeve_code, collar_code, closure_code,
                    leg_shape_code, material_tags_json
                FROM fashion_reference_garments
                ORDER BY job_id
                """)) {
            while (result.next()) {
                rows.add(new EffectiveFact(result.getString("job_id"), result.getString("source_number"),
                        result.getInt("item_index"), result.getString("category_code"),
                        result.getString("cutout_sha256"), new FactValues(result.getString("display_name"),
                        result.getString("sub_category_code"), result.getString("color_primary"),
                        result.getString("fit_code"), result.getString("pattern_code"),
                        result.getString("silhouette_code"), result.getString("length_code"),
                        result.getString("sleeve_code"), result.getString("collar_code"),
                        result.getString("closure_code"), result.getString("leg_shape_code"),
                        stringList(result.getString("material_tags_json")))));
            }
        }
        return rows;
    }

    private List<Map<String, Object>> compare(List<EffectiveFact> expected, List<EffectiveFact> actual) {
        Map<String, EffectiveFact> expectedByJob = byJob(expected);
        Map<String, EffectiveFact> actualByJob = byJob(actual);
        List<Map<String, Object>> mismatches = new ArrayList<>();
        for (String jobId : expectedByJob.keySet()) {
            EffectiveFact expectedFact = expectedByJob.get(jobId);
            EffectiveFact actualFact = actualByJob.get(jobId);
            if (!expectedFact.equals(actualFact)) {
                Map<String, Object> mismatch = new LinkedHashMap<>();
                mismatch.put("jobId", jobId);
                mismatch.put("expected", expectedFact);
                mismatch.put("actual", actualFact);
                mismatches.add(mismatch);
            }
        }
        for (String jobId : actualByJob.keySet()) {
            if (!expectedByJob.containsKey(jobId)) {
                mismatches.add(Map.of("jobId", jobId, "expected", "MISSING", "actual", actualByJob.get(jobId)));
            }
        }
        return mismatches;
    }

    private static Map<String, EffectiveFact> byJob(List<EffectiveFact> facts) {
        Map<String, EffectiveFact> result = new LinkedHashMap<>();
        for (EffectiveFact fact : facts) {
            EffectiveFact previous = result.put(fact.jobId(), fact);
            if (previous != null) throw new IllegalStateException("duplicate jobId: " + fact.jobId());
        }
        return result;
    }

    private List<String> stringList(String json) throws Exception {
        JsonNode node = objectMapper.readTree(json == null || json.isBlank() ? "[]" : json);
        List<String> result = new ArrayList<>();
        if (node.isArray()) node.forEach(item -> { if (item.isTextual()) result.add(item.asText()); });
        return result;
    }

    private static List<Map<String, Object>> batchRegistry(List<AppliedCorrection> corrections) {
        Map<Long, Map<String, Object>> batches = new LinkedHashMap<>();
        for (AppliedCorrection correction : corrections) {
            Map<String, Object> batch = batches.computeIfAbsent(correction.batchId(), ignored -> {
                Map<String, Object> value = new LinkedHashMap<>();
                value.put("batchId", correction.batchId());
                value.put("batchCode", correction.batchCode());
                value.put("status", correction.batchStatus());
                value.put("correctionCount", 0);
                return value;
            });
            batch.put("correctionCount", ((Integer) batch.get("correctionCount")) + 1);
        }
        return List.copyOf(batches.values());
    }

    private Properties loadProperties(Path path) throws Exception {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key, "").strip();
        if (value.isBlank()) throw new IllegalStateException(key + " is required for Phase 19 read-only probe");
        return value;
    }

    private void write(Path path, Object value) throws Exception {
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(path.toFile(), value);
    }
}
