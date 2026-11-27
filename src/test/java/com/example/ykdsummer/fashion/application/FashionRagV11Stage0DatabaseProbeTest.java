package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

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

/** Explicit read-only MySQL snapshot for the Fashion RAG v1.1 Stage 0 baseline. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.stage0.db.live", matches = "true")
class FashionRagV11Stage0DatabaseProbeTest {
    private static final Path DEFAULT_PROPERTIES = Path.of("src/main/resources/application-local.properties");
    private static final Path DEFAULT_OUTPUT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase0-baseline/mysql-live-snapshot.json");

    @Test
    void capturesSchemaAndReferenceCountsWithoutWriting() throws Exception {
        Path propertiesFile = Path.of(System.getProperty("fashion.rag.v11.stage0.db.properties",
                DEFAULT_PROPERTIES.toString()));
        Path output = Path.of(System.getProperty("fashion.rag.v11.stage0.db.output",
                DEFAULT_OUTPUT.toString()));
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(propertiesFile, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }

        String jdbcUrl = required(properties, "app.persistence.jdbc-url");
        String username = required(properties, "app.persistence.username");
        String password = properties.getProperty("app.persistence.password", "");
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("version", "fashion-rag-v1.1-stage0-mysql-snapshot");
        snapshot.put("capturedAt", Instant.now().toString());
        snapshot.put("database", databaseName(jdbcUrl));
        snapshot.put("readOnly", true);
        snapshot.put("writesPerformed", false);

        try (Connection connection = DriverManager.getConnection(jdbcUrl, username, password)) {
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            snapshot.put("serverVersion", connection.getMetaData().getDatabaseProductVersion());
            snapshot.put("migrationHistory", rows(connection, """
                    SELECT installed_rank, version, description, type, script, checksum, success
                    FROM flyway_schema_history
                    ORDER BY installed_rank
                    """));
            Map<String, Long> tableCounts = new LinkedHashMap<>();
            tableCounts.put("fashion_reference_looks", scalar(connection,
                    "SELECT COUNT(*) FROM fashion_reference_looks"));
            tableCounts.put("fashion_reference_garments", scalar(connection,
                    "SELECT COUNT(*) FROM fashion_reference_garments"));
            tableCounts.put("fashion_reference_correction_batches", scalar(connection,
                    "SELECT COUNT(*) FROM fashion_reference_correction_batches"));
            tableCounts.put("fashion_reference_correction_items", scalar(connection,
                    "SELECT COUNT(*) FROM fashion_reference_correction_items"));
            tableCounts.put("fashion_reference_semantic_index_jobs", scalar(connection,
                    "SELECT COUNT(*) FROM fashion_reference_semantic_index_jobs"));
            snapshot.put("tableCounts", tableCounts);
            snapshot.put("semanticJobsByStatus", rows(connection, """
                    SELECT status, COUNT(*) AS count
                    FROM fashion_reference_semantic_index_jobs
                    GROUP BY status
                    ORDER BY status
                    """));
            snapshot.put("ready", true);
            connection.rollback();
        }

        Files.createDirectories(output.getParent());
        new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(output.toFile(), snapshot);

        @SuppressWarnings("unchecked")
        Map<String, Long> counts = (Map<String, Long>) snapshot.get("tableCounts");
        assertThat(counts.get("fashion_reference_looks")).isEqualTo(
                Long.getLong("fashion.rag.v11.stage0.expected.looks", 296L));
        assertThat(counts.get("fashion_reference_garments")).isEqualTo(
                Long.getLong("fashion.rag.v11.stage0.expected.garments", 639L));
        assertThat(snapshot.get("writesPerformed")).isEqualTo(false);
    }

    private static List<Map<String, Object>> rows(Connection connection, String sql) throws Exception {
        List<Map<String, Object>> values = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            int columns = result.getMetaData().getColumnCount();
            while (result.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int index = 1; index <= columns; index++) {
                    row.put(result.getMetaData().getColumnLabel(index), result.getObject(index));
                }
                values.add(row);
            }
        }
        return values;
    }

    private static long scalar(Connection connection, String sql) throws Exception {
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            assertThat(result.next()).isTrue();
            return result.getLong(1);
        }
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key, "").strip();
        if (value.isBlank()) throw new IllegalStateException(key + " is required for the read-only Stage 0 probe");
        return value;
    }

    private static String databaseName(String jdbcUrl) {
        int slash = jdbcUrl.lastIndexOf('/');
        String value = slash < 0 ? "" : jdbcUrl.substring(slash + 1);
        int query = value.indexOf('?');
        return query < 0 ? value : value.substring(0, query);
    }
}
