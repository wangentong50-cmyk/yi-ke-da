package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.config.ChatCompletionsConnectionProperties;
import com.example.ykdsummer.ai.model.AiImage;
import com.example.ykdsummer.fashion.application.CleanFashionDatasetAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Second-pass triage for only the 26 unresolved UNKNOWN breathability rows. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.fabric.vision.pass2.live", matches = "true")
class FashionRemainingFabricVisionReviewPass2LiveProbeTest {
    private static final Path PROPERTIES = Path.of("src/main/resources/application-local.properties");
    private static final Path DATASET = Path.of("D:/小红书/wet/纯净数据_20260801");
    private static final Path FIRST_REPORT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/auto-vision/"
                    + "remaining-unknown-breathability-vision-review.json");
    private static final Path OUTPUT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/auto-vision-pass2");
    private static final Set<String> VALUES = Set.of("HIGH", "MEDIUM", "LOW", "UNKNOWN");
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void rechecksOnlyUnresolvedRowsWithBoundedConcurrency() throws Exception {
        var clean = new CleanFashionDatasetAdapter(objectMapper).preflight(DATASET);
        assertThat(clean.ready()).as(clean.issues().toString()).isTrue();
        Map<String, CleanFashionDatasetAdapter.ResolvedAsset> byJob = clean.items().stream()
                .collect(java.util.stream.Collectors.toMap(CleanFashionDatasetAdapter.ResolvedAsset::jobId, value -> value));
        JsonNode first = objectMapper.readTree(Files.readString(FIRST_REPORT, StandardCharsets.UTF_8));
        List<JsonNode> unresolved = new ArrayList<>();
        first.path("rows").forEach(row -> {
            if ("HUMAN_REVIEW_REQUIRED".equals(row.path("reviewStatus").asText())) unresolved.add(row);
        });
        unresolved.sort(Comparator.comparing(row -> row.path("jobId").asText()));
        assertThat(unresolved).hasSize(26);

        Properties props = loadProperties(PROPERTIES);
        AiProperties ai = new AiProperties();
        ai.setVisionModel(props.getProperty("app.ai.vision-model", "qwen3.8-max"));
        ai.setVisionTimeout(Duration.ofSeconds(90));
        ai.setVisionMaxCompletionTokens(256);
        ai.setVisionReasoningEffort("none");
        ChatCompletionsConnectionProperties connection = new ChatCompletionsConnectionProperties();
        connection.setBaseUrl(required(props, "spring.ai.openai.base-url"));
        connection.setApiKey(required(props, "spring.ai.openai.api-key"));
        ChatCompletionsVisionGateway gateway = new ChatCompletionsVisionGateway(objectMapper, connection, ai);
        Files.createDirectories(OUTPUT.resolve("items"));
        int concurrency = boundedInt(System.getProperty("fashion.rag.v11.fabric.vision.pass2.concurrency", "4"), 1, 8);
        ExecutorService executor = Executors.newFixedThreadPool(concurrency);
        try {
            List<Future<Map<String, Object>>> futures = new ArrayList<>();
            for (JsonNode row : unresolved) {
                CleanFashionDatasetAdapter.ResolvedAsset asset = byJob.get(row.path("jobId").asText());
                assertThat(asset).isNotNull();
                futures.add(executor.submit(() -> audit(gateway, asset, ai.getVisionModel(), OUTPUT.resolve("items"))));
            }
            for (Future<Map<String, Object>> future : futures) future.get();
        } finally {
            executor.shutdown();
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (JsonNode source : unresolved) {
            Path path = OUTPUT.resolve("items").resolve(source.path("jobId").asText() + ".json");
            assertThat(Files.isRegularFile(path)).isTrue();
            rows.add(objectMapper.readValue(Files.readString(path, StandardCharsets.UTF_8), Map.class));
        }
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("version", "fashion-rag-v1.1-phase19-remaining-fabric-vision-triage-pass2-v1");
        report.put("generatedAt", Instant.now().toString());
        report.put("model", ai.getVisionModel());
        report.put("sourceReport", FIRST_REPORT.toAbsolutePath().normalize().toString());
        report.put("sourceCount", rows.size());
        report.put("writesPerformed", false);
        report.put("statusCounts", rows.stream().collect(java.util.stream.Collectors.groupingBy(
                row -> String.valueOf(row.get("reviewStatus")), LinkedHashMap::new, java.util.stream.Collectors.counting())));
        report.put("rows", rows);
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(
                OUTPUT.resolve("remaining-unknown-breathability-vision-review-pass2.json").toFile(), report);
    }

    private Map<String, Object> audit(ChatCompletionsVisionGateway gateway,
            CleanFashionDatasetAdapter.ResolvedAsset asset, String model, Path itemDir) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("jobId", asset.jobId());
        row.put("itemIndex", asset.itemIndex());
        row.put("categoryCode", asset.category());
        row.put("displayName", asset.metadata().path("displayName").asText());
        row.put("cutoutSha256", asset.cutoutSha256());
        row.put("sourceBreathability", "UNKNOWN");
        row.put("model", model);
        row.put("writesPerformed", false);
        try {
            String raw = null;
            Exception last = null;
            for (int attempt = 1; attempt <= 3; attempt++) {
                try {
                    raw = gateway.inspect(prompt(asset), new AiImage("image/png",
                            Files.readAllBytes(asset.cutoutPath()), AiImage.Detail.AUTO));
                    break;
                } catch (Exception failure) {
                    last = failure;
                    if (attempt < 3) Thread.sleep(500L * attempt);
                }
            }
            if (raw == null) throw last == null ? new IllegalStateException("empty vision result") : last;
            JsonNode parsed = objectMapper.readTree(extractJson(raw));
            String value = code(parsed.path("breathability").path("value").asText(
                    parsed.path("breathability").asText("UNKNOWN")));
            if (!VALUES.contains(value)) value = "UNKNOWN";
            double confidence = parsed.path("breathability").isObject()
                    ? parsed.path("breathability").path("confidence").asDouble(0d)
                    : parsed.path("confidence").asDouble(0d);
            String evidence = parsed.path("breathability").isObject()
                    ? parsed.path("breathability").path("evidence").asText("").strip()
                    : parsed.path("evidence").asText("").strip();
            row.put("visionBreathability", value);
            row.put("visionConfidence", confidence);
            row.put("evidence", evidence);
            row.put("reviewStatus", !"UNKNOWN".equals(value) && confidence >= 0.80d && evidence.length() >= 8
                    ? "VISUAL_ESTIMATE_PENDING" : "HUMAN_REVIEW_REQUIRED");
            row.put("rawResponse", raw.length() > 4_000 ? raw.substring(0, 4_000) : raw);
        } catch (Exception failure) {
            row.put("visionBreathability", "UNKNOWN");
            row.put("visionConfidence", 0d);
            row.put("evidence", "视觉模型未返回可审计结果");
            row.put("reviewStatus", "HUMAN_REVIEW_REQUIRED");
            row.put("errorType", failure.getClass().getSimpleName());
        }
        writeCheckpoint(itemDir.resolve(asset.jobId() + ".json"), row);
        return row;
    }

    private String prompt(CleanFashionDatasetAdapter.ResolvedAsset asset) {
        return "这是服装抠图，请只根据可见面料结构给出透气性粗粒度估计。"
                + "可以使用织法密度、网眼/镂空、透明度、致密斜纹、涂层和明显厚重感。"
                + "普通不透明、无网眼的棉针织或梭织可估为 MEDIUM；明显致密厚重或涂层可估 LOW；"
                + "明显网眼、镂空、半透明或疏松织法可估 HIGH。只有图片遮挡、分辨率不足、完全看不清结构时才用 UNKNOWN。"
                + "不要根据颜色、季节、名称或类别猜测。只返回 JSON："
                + "{\"breathability\":{\"value\":\"HIGH|MEDIUM|LOW|UNKNOWN\",\"confidence\":0到1,\"evidence\":\"可见依据\"}}。"
                + "类别参考：" + asset.category();
    }

    private void writeCheckpoint(Path target, Map<String, Object> row) {
        try {
            Path temp = target.resolveSibling(target.getFileName() + ".tmp-" + Thread.currentThread().threadId());
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), row);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception failure) {
            throw new IllegalStateException("failed to write pass2 checkpoint", failure);
        }
    }

    private Properties loadProperties(Path path) throws Exception {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) { properties.load(reader); }
        return properties;
    }

    private static int boundedInt(String raw, int min, int max) {
        try { return Math.max(min, Math.min(max, Integer.parseInt(raw))); }
        catch (NumberFormatException ignored) { return min; }
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key, "").strip();
        if (value.isBlank() || value.equalsIgnoreCase("not-configured")) throw new IllegalStateException(key + " is not configured");
        return value;
    }

    private static String code(String value) {
        return value == null ? "" : value.strip().toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
    }

    private static String extractJson(String raw) {
        String value = raw == null ? "" : raw.strip();
        int start = value.indexOf('{');
        int end = value.lastIndexOf('}');
        if (start < 0 || end < start) throw new IllegalArgumentException("vision response does not contain JSON");
        return value.substring(start, end + 1);
    }
}
