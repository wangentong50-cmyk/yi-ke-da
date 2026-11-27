import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/** Local-only, read-only live matrix runner. It never clears memory and never invokes write fixtures. */
public final class DeepSeekReadonlyMatrix {
    private static final Set<String> WRITE_CASES = Set.of(
            "G01-06", "G02-06", "G03-08", "G07-01", "G07-04", "G07-08",
            "G08-01", "G08-02", "G08-03", "G08-04", "G08-05", "G08-07",
            "G08-08", "G08-09", "G10-02", "G10-03", "G10-05", "G10-06",
            "G10-08", "G10-09", "G12-03");

    private DeepSeekReadonlyMatrix() {}

    public static void main(String[] args) throws Exception {
        Path root = Path.of(".").toAbsolutePath().normalize();
        Path config = root.resolve("application-local.properties");
        Path manifest = root.resolve("scripts/agent-live-full.tsv");
        Path output = root.resolve("target/agent-deepseek-readonly-99.jsonl");
        Properties properties = new Properties();
        try (var input = Files.newInputStream(config)) {
            properties.load(input);
        }

        String externalUser;
        try (var connection = DriverManager.getConnection(
                properties.getProperty("app.persistence.jdbc-url"),
                properties.getProperty("app.persistence.username"),
                properties.getProperty("app.persistence.password"));
             var statement = connection.prepareStatement("SELECT external_user_id FROM app_users WHERE id = ?")) {
            statement.setLong(1, 23L);
            try (var result = statement.executeQuery()) {
                if (!result.next()) throw new IllegalStateException("test user not found");
                externalUser = result.getString(1);
            }
        }

        List<String> cases = Files.readAllLines(manifest, StandardCharsets.UTF_8).stream()
                .map(line -> line.replace("\uFEFF", ""))
                .filter(line -> !line.isBlank() && !line.startsWith("#"))
                .filter(line -> !WRITE_CASES.contains(line.split("\t", 3)[0]))
                .toList();
        ObjectMapper mapper = new ObjectMapper();
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        Files.createDirectories(output.getParent());

        int httpOk = 0;
        int nonOk = 0;
        int runnerErrors = 0;
        long maxMs = 0;
        List<Long> durations = new ArrayList<>();
        try (var writer = Files.newBufferedWriter(output, StandardCharsets.UTF_8)) {
            System.out.println("READONLY_MATRIX_TOTAL=" + cases.size());
            for (int index = 0; index < cases.size(); index++) {
                String[] parts = cases.get(index).split("\t", 3);
                String caseId = parts[0];
                String prompt = parts.length > 2 ? parts[2] : "";
                String body = mapper.writeValueAsString(Map.of(
                        "userId", externalUser,
                        "prompt", prompt,
                        "clearMemory", false));
                int status = 0;
                String responseBody;
                long started = System.nanoTime();
                try {
                    HttpRequest request = HttpRequest.newBuilder(
                                    URI.create("http://127.0.0.1:8080/api/ilink/acceptance/dry-run"))
                            .timeout(Duration.ofSeconds(150))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                            .build();
                    HttpResponse<String> response = client.send(request,
                            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                    status = response.statusCode();
                    responseBody = response.body();
                } catch (Exception failure) {
                    runnerErrors++;
                    responseBody = "runner_error:" + failure.getClass().getSimpleName();
                }
                long durationMs = (System.nanoTime() - started) / 1_000_000;
                durations.add(durationMs);
                maxMs = Math.max(maxMs, durationMs);
                if (status >= 200 && status < 300) httpOk++; else nonOk++;
                writer.write(mapper.writeValueAsString(Map.of(
                        "caseId", caseId,
                        "status", status,
                        "durationMs", durationMs,
                        "bodyBase64", Base64.getEncoder().encodeToString(
                                responseBody.getBytes(StandardCharsets.UTF_8)))));
                writer.newLine();
                writer.flush();
                if ((index + 1) % 5 == 0 || index == cases.size() - 1) {
                    System.out.println("READONLY_PROGRESS=" + (index + 1) + "/" + cases.size()
                            + " HTTP_OK=" + httpOk + " NON_OK=" + nonOk + " LAST_MS=" + durationMs);
                }
                Thread.sleep(300);
            }
        }
        Collections.sort(durations);
        long p50 = durations.get(durations.size() / 2);
        long p95 = durations.get(Math.min(durations.size() - 1,
                (int) Math.ceil(durations.size() * 0.95) - 1));
        System.out.println("READONLY_RESULT=TOTAL:" + cases.size()
                + " HTTP_OK:" + httpOk
                + " NON_OK:" + nonOk
                + " RUNNER_ERRORS:" + runnerErrors
                + " P50_MS:" + p50
                + " P95_MS:" + p95
                + " MAX_MS:" + maxMs
                + " OUTPUT:" + output);
    }
}
