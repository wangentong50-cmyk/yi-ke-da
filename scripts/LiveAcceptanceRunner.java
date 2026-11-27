import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Local-only acceptance runner. It never prints the resolved iLink identity. */
public final class LiveAcceptanceRunner {
    private LiveAcceptanceRunner() { }

    public static void main(String[] args) throws Exception {
        Map<String, String> options = parseOptions(args);
        Path manifest = Path.of(required(options, "manifest"));
        Path output = Path.of(required(options, "output"));
        String appUserId = options.get("app-user-id");
        String jdbcUrl = option(options, "jdbc-url", env("PERSISTENCE_JDBC_URL",
                "jdbc:mysql://127.0.0.1:3306/ykd_summer?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"));
        String jdbcUser = option(options, "jdbc-user", env("PERSISTENCE_USERNAME", "root"));
        String jdbcPassword = option(options, "jdbc-password", env("PERSISTENCE_PASSWORD", "123456"));
        String baseUrl = option(options, "base-url", "http://127.0.0.1:8080");
        boolean shadowMode = Boolean.parseBoolean(option(options, "shadow-mode", "false"));
        boolean clearEach = Boolean.parseBoolean(option(options, "clear-each", "false"));
        long pauseMillis = Long.parseLong(option(options, "pause-ms", "1200"));
        int startIndex = Integer.parseInt(option(options, "start-index", "0"));
        int limit = Integer.parseInt(option(options, "limit", "0"));

        String externalUserId = options.containsKey("external-user-id")
                ? required(options, "external-user-id")
                : resolveExternalUserId(jdbcUrl, jdbcUser, jdbcPassword, requiredValue(appUserId, "app-user-id"));
        List<Case> cases = readCases(manifest, startIndex, limit);
        Files.createDirectories(output.toAbsolutePath().getParent());
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        try (var writer = Files.newBufferedWriter(output, StandardCharsets.UTF_8)) {
            for (Case testCase : cases) {
                Instant started = Instant.now();
                int status = 0;
                String body;
                try {
                            String json = "{\"userId\":\"" + escapeJson(externalUserId)
                            + "\",\"prompt\":\"" + escapeJson(testCase.prompt)
                            + "\",\"clearMemory\":" + (clearEach || testCase.clearMemory)
                            + ",\"shadowMode\":" + shadowMode + "}";
                    HttpRequest request = HttpRequest.newBuilder()
                            .uri(URI.create(baseUrl + "/api/ilink/acceptance/dry-run"))
                            .timeout(Duration.ofMinutes(3))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                            .build();
                    HttpResponse<String> response = client.send(request,
                            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                    status = response.statusCode();
                    body = response.body();
                } catch (Exception failure) {
                    body = "runner_error: " + failure.getClass().getSimpleName() + ": " + safeMessage(failure);
                }
                long durationMs = Duration.between(started, Instant.now()).toMillis();
                writer.write("{\"caseId\":\"" + escapeJson(testCase.caseId)
                        + "\",\"status\":" + status
                        + ",\"ok\":" + (status >= 200 && status < 300)
                        + ",\"durationMs\":" + durationMs
                        + ",\"body\":\"" + escapeJson(body) + "\"}");
                writer.newLine();
                writer.flush();
                if (pauseMillis > 0) Thread.sleep(pauseMillis);
            }
        }
        System.out.println("completedCases=" + cases.size() + ", output=" + output.toAbsolutePath());
    }

    private static String resolveExternalUserId(String jdbcUrl, String jdbcUser,
                                                String jdbcPassword, String appUserId) throws Exception {
        String sql = "SELECT external_user_id FROM app_users WHERE id = ?";
        try (Connection connection = DriverManager.getConnection(jdbcUrl, jdbcUser, jdbcPassword);
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, Long.parseLong(appUserId));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) throw new IllegalStateException("app user not found");
                return result.getString(1);
            }
        }
    }

    private static List<Case> readCases(Path manifest, int startIndex, int limit) throws IOException {
        List<Case> cases = new ArrayList<>();
        int rowIndex = 0;
        for (String line : Files.readAllLines(manifest, StandardCharsets.UTF_8)) {
            line = line.replace("\uFEFF", "");
            if (line.isBlank() || line.startsWith("#")) continue;
            if (rowIndex++ < Math.max(0, startIndex)) continue;
            String[] fields = line.split("\\t", 3);
            if (fields.length != 3) throw new IllegalArgumentException("manifest row must have 3 tab-separated fields");
            cases.add(new Case(fields[0], Boolean.parseBoolean(fields[1]), fields[2]));
            if (limit > 0 && cases.size() >= limit) break;
        }
        return cases;
    }

    private static Map<String, String> parseOptions(String[] args) {
        Map<String, String> options = new HashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (!arg.startsWith("--") || i + 1 >= args.length) throw new IllegalArgumentException("invalid option");
            options.put(arg.substring(2), args[++i]);
        }
        return options;
    }

    private static String required(Map<String, String> options, String name) {
        String value = options.get(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("missing --" + name);
        return value;
    }

    private static String requiredValue(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(
                "missing --" + name + " or --external-user-id");
        return value;
    }

    private static String option(Map<String, String> options, String name, String fallback) {
        return options.getOrDefault(name, fallback);
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String safeMessage(Throwable failure) {
        String message = failure.getMessage();
        return message == null || message.isBlank() ? "<no message>" : message.replaceAll("[\\r\\n]+", " ");
    }

    private static String escapeJson(String value) {
        if (value == null) return "";
        StringBuilder escaped = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> escaped.append("\\\\");
                case '"' -> escaped.append("\\\"");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> escaped.append(c);
            }
        }
        return escaped.toString();
    }

    private record Case(String caseId, boolean clearMemory, String prompt) { }
}
