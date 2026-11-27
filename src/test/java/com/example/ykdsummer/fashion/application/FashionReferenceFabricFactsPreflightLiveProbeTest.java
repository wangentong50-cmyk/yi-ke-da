package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Read-only Stage C identity and fabric-fact preflight before V27 is applied. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.fabric.preflight.live", matches = "true")
class FashionReferenceFabricFactsPreflightLiveProbeTest {
    private static final Path DEFAULT_PROPERTIES = Path.of("src/main/resources/application-local.properties");
    private static final Path DEFAULT_DATASET = Path.of("D:/小红书/wet/纯净数据_20260801");
    private static final Path DEFAULT_OUTPUT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/fabric-facts-preflight.json");
    private static final int EXPECTED_COUNT = 639;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void verifiesCleanFactsAndExistingMysqlIdentityWithoutWriting() throws Exception {
        Path propertiesFile = Path.of(System.getProperty("fashion.rag.v11.fabric.properties",
                DEFAULT_PROPERTIES.toString()));
        Path datasetRoot = Path.of(System.getProperty("fashion.rag.v11.fabric.dataset",
                DEFAULT_DATASET.toString()));
        Path output = Path.of(System.getProperty("fashion.rag.v11.fabric.output", DEFAULT_OUTPUT.toString()));

        CleanFashionDatasetAdapter.PreflightReport clean = new CleanFashionDatasetAdapter(objectMapper)
                .preflight(datasetRoot);
        assertThat(clean.ready()).as(clean.issues().toString()).isTrue();
        assertThat(clean.items()).hasSize(EXPECTED_COUNT);

        List<Fact> expected = clean.items().stream().map(this::fact).toList();
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("version", "fashion-rag-v1.1-phase19-fabric-facts-preflight-v1");
        report.put("generatedAt", Instant.now().toString());
        report.put("datasetRoot", datasetRoot.toAbsolutePath().normalize().toString());
        report.put("manifestSha256", sha256(datasetRoot.resolve("metadata/穿搭图片标准化标注_纯净单品.json")));
        report.put("sourceCount", expected.size());
        report.put("sourceDistributions", distributions(expected));
        report.put("sourceIdentityIssues", identityIssues(expected));
        report.put("writesPerformed", false);
        report.put("mysqlReadOnly", true);

        Properties properties = loadProperties(propertiesFile);
        List<DbIdentity> actual;
        try (Connection connection = DriverManager.getConnection(required(properties, "app.persistence.jdbc-url"),
                required(properties, "app.persistence.username"), properties.getProperty("app.persistence.password", ""))) {
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            actual = readIdentities(connection);
            connection.rollback();
        }

        List<Map<String, Object>> mismatches = compareIdentities(expected, actual);
        report.put("mysqlCount", actual.size());
        report.put("mysqlIdentityMismatches", mismatches);
        report.put("ready", expected.size() == EXPECTED_COUNT && actual.size() == EXPECTED_COUNT
                && identityIssues(expected).isEmpty() && mismatches.isEmpty());
        Files.createDirectories(output.toAbsolutePath().normalize().getParent());
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), report);

        assertThat(actual).hasSize(EXPECTED_COUNT);
        assertThat(mismatches).as(mismatches.toString()).isEmpty();
    }

    private Fact fact(CleanFashionDatasetAdapter.ResolvedAsset asset) {
        JsonNode metadata = asset.metadata();
        JsonNode fabric = metadata.path("fabricProperties");
        return new Fact(asset.jobId(), asset.itemIndex(), asset.category(), asset.cutoutSha256(),
                code(fabric.path("thickness").asText()), code(fabric.path("breathability").asText()));
    }

    private List<DbIdentity> readIdentities(Connection connection) throws Exception {
        List<DbIdentity> rows = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery("""
                SELECT job_id, item_index, category_code, cutout_sha256
                FROM fashion_reference_garments ORDER BY job_id
                """)) {
            while (result.next()) rows.add(new DbIdentity(result.getString("job_id"), result.getInt("item_index"),
                    code(result.getString("category_code")), result.getString("cutout_sha256")));
        }
        return rows;
    }

    private List<Map<String, Object>> compareIdentities(List<Fact> expected, List<DbIdentity> actual) {
        Map<String, Fact> e = new TreeMap<>();
        Map<String, DbIdentity> a = new TreeMap<>();
        List<Map<String, Object>> issues = new ArrayList<>();
        for (Fact fact : expected) if (e.put(fact.jobId(), fact) != null) issues.add(Map.of("jobId", fact.jobId(), "issue", "DUPLICATE_SOURCE_JOB_ID"));
        for (DbIdentity row : actual) if (a.put(row.jobId(), row) != null) issues.add(Map.of("jobId", row.jobId(), "issue", "DUPLICATE_MYSQL_JOB_ID"));
        for (String jobId : e.keySet()) {
            Fact left = e.get(jobId);
            DbIdentity right = a.get(jobId);
            if (right == null) { issues.add(Map.of("jobId", jobId, "issue", "MYSQL_ROW_MISSING")); continue; }
            if (left.itemIndex() != right.itemIndex() || !left.category().equalsIgnoreCase(right.category())
                    || !left.cutoutSha256().equalsIgnoreCase(right.cutoutSha256())) {
                issues.add(Map.of("jobId", jobId, "issue", "IDENTITY_MISMATCH", "source", left, "mysql", right));
            }
        }
        for (String jobId : a.keySet()) if (!e.containsKey(jobId)) issues.add(Map.of("jobId", jobId, "issue", "MYSQL_EXTRA_ROW"));
        return issues;
    }

    private Map<String, Map<String, Integer>> distributions(List<Fact> facts) {
        Map<String, Map<String, Integer>> result = new LinkedHashMap<>();
        result.put("thickness", count(facts, Fact::thickness));
        result.put("breathability", count(facts, Fact::breathability));
        result.put("category", count(facts, Fact::category));
        return result;
    }

    private List<Map<String, Object>> identityIssues(List<Fact> facts) {
        Map<String, Integer> seen = new TreeMap<>();
        List<Map<String, Object>> issues = new ArrayList<>();
        for (Fact fact : facts) {
            seen.merge(fact.jobId(), 1, Integer::sum);
            if (fact.cutoutSha256().isBlank() || !fact.cutoutSha256().matches("[0-9a-fA-F]{64}"))
                issues.add(Map.of("jobId", fact.jobId(), "issue", "INVALID_CUTOUT_SHA256"));
            if (fact.thickness().isBlank() || fact.breathability().isBlank())
                issues.add(Map.of("jobId", fact.jobId(), "issue", "FABRIC_PROPERTY_MISSING"));
        }
        seen.forEach((jobId, count) -> { if (count > 1) issues.add(Map.of("jobId", jobId, "issue", "DUPLICATE_SOURCE_JOB_ID", "count", count)); });
        return issues;
    }

    private Map<String, Integer> count(List<Fact> facts, java.util.function.Function<Fact, String> selector) {
        Map<String, Integer> result = new TreeMap<>();
        facts.forEach(fact -> result.merge(selector.apply(fact), 1, Integer::sum));
        return result;
    }

    private Properties loadProperties(Path path) throws Exception {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) { properties.load(reader); }
        return properties;
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key, "").strip();
        if (value.isBlank()) throw new IllegalStateException(key + " is required for read-only preflight");
        return value;
    }

    private static String sha256(Path path) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(path)));
    }

    private static String code(String value) {
        return value == null ? "" : value.strip().toUpperCase().replace(' ', '_').replace('-', '_');
    }

    private record Fact(String jobId, int itemIndex, String category, String cutoutSha256,
            String thickness, String breathability) { }
    private record DbIdentity(String jobId, int itemIndex, String category, String cutoutSha256) { }
}
