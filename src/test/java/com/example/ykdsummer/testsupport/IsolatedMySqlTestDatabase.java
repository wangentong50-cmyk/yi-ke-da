package com.example.ykdsummer.testsupport;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import java.util.regex.Pattern;
import org.flywaydb.core.Flyway;

/**
 * Creates a disposable MySQL schema for an integration test so repository-wide queries cannot
 * observe or mutate rows from the developer's normal local database.
 */
public final class IsolatedMySqlTestDatabase implements AutoCloseable {
    private static final String DEFAULT_URL =
            "jdbc:mysql://127.0.0.1:3306/ykd_summer?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai";
    private static final Pattern SAFE_SCHEMA_NAME = Pattern.compile("ykd_it_[a-f0-9]{20}");

    private final HikariDataSource adminDataSource;
    private final HikariDataSource testDataSource;
    private final String schemaName;
    private boolean closed;

    private IsolatedMySqlTestDatabase(
            HikariDataSource adminDataSource,
            HikariDataSource testDataSource,
            String schemaName
    ) {
        this.adminDataSource = adminDataSource;
        this.testDataSource = testDataSource;
        this.schemaName = schemaName;
    }

    public static IsolatedMySqlTestDatabase openFromEnvironment() {
        String sourceUrl = System.getenv().getOrDefault("PERSISTENCE_JDBC_URL", DEFAULT_URL);
        String username = System.getenv().getOrDefault("PERSISTENCE_USERNAME", "root");
        String password = requiredEnvironment("PERSISTENCE_PASSWORD");
        String schemaName = "ykd_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);

        HikariDataSource admin = dataSource(sourceUrl, username, password, "ykd-it-admin");
        HikariDataSource isolated = null;
        try {
            executeSchemaStatement(admin, "CREATE DATABASE `" + schemaName
                    + "` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
            isolated = dataSource(replaceSchema(sourceUrl, schemaName), username, password, "ykd-it-test");
            Flyway.configure()
                    .dataSource(isolated)
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();
            return new IsolatedMySqlTestDatabase(admin, isolated, schemaName);
        } catch (RuntimeException exception) {
            if (isolated != null) isolated.close();
            dropSchemaQuietly(admin, schemaName);
            admin.close();
            throw exception;
        }
    }

    public HikariDataSource dataSource() {
        return testDataSource;
    }

    public String jdbcUrl() {
        return testDataSource.getJdbcUrl();
    }

    public String username() {
        return testDataSource.getUsername();
    }

    public String password() {
        return testDataSource.getPassword();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        testDataSource.close();
        try {
            executeSchemaStatement(adminDataSource, "DROP DATABASE `" + validatedSchemaName(schemaName) + "`");
        } finally {
            adminDataSource.close();
        }
    }

    static String replaceSchema(String jdbcUrl, String schemaName) {
        validatedSchemaName(schemaName);
        if (jdbcUrl == null || !jdbcUrl.startsWith("jdbc:mysql://")) {
            throw new IllegalArgumentException("Only jdbc:mysql URLs are supported");
        }
        int queryStart = jdbcUrl.indexOf('?');
        String pathPart = queryStart >= 0 ? jdbcUrl.substring(0, queryStart) : jdbcUrl;
        String queryPart = queryStart >= 0 ? jdbcUrl.substring(queryStart) : "";
        int authorityStart = "jdbc:mysql://".length();
        int databaseSlash = pathPart.indexOf('/', authorityStart);
        String server = databaseSlash >= 0 ? pathPart.substring(0, databaseSlash) : pathPart;
        return server + "/" + schemaName + queryPart;
    }

    private static HikariDataSource dataSource(String url, String username, String password, String poolName) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(url);
        config.setUsername(username);
        config.setPassword(password);
        config.setMaximumPoolSize(4);
        config.setMinimumIdle(0);
        config.setPoolName(poolName + "-" + UUID.randomUUID().toString().substring(0, 8));
        return new HikariDataSource(config);
    }

    private static void executeSchemaStatement(HikariDataSource dataSource, String sql) {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException exception) {
            throw new IllegalStateException("Could not manage isolated MySQL test schema", exception);
        }
    }

    private static void dropSchemaQuietly(HikariDataSource admin, String schemaName) {
        try {
            executeSchemaStatement(admin, "DROP DATABASE IF EXISTS `" + validatedSchemaName(schemaName) + "`");
        } catch (RuntimeException ignored) {
            // Preserve the original setup failure. The random schema name is still logged by MySQL/Flyway if needed.
        }
    }

    private static String validatedSchemaName(String schemaName) {
        if (schemaName == null || !SAFE_SCHEMA_NAME.matcher(schemaName).matches()) {
            throw new IllegalArgumentException("Unsafe integration-test schema name");
        }
        return schemaName;
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " must be set for integration tests");
        }
        return value;
    }
}
