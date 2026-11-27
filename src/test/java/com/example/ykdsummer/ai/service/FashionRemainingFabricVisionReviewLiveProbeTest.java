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
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Opt-in multimodal triage for the remaining UNKNOWN breathability facts. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.fabric.vision.live", matches = "true")
class FashionRemainingFabricVisionReviewLiveProbeTest {
    private static final Path DEFAULT_PROPERTIES = Path.of("src/main/resources/application-local.properties");
    private static final Path DEFAULT_DATASET = Path.of("D:/小红书/wet/纯净数据_20260801");
    private static final Path DEFAULT_REVIEW_CANDIDATES = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/review-assets/fabric-review-candidates-36.json");
    private static final Path DEFAULT_OUTPUT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/auto-vision");
    private static final Set<String> BREATHABILITY = Set.of("HIGH", "MEDIUM", "LOW", "UNKNOWN");
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void triagesRemainingUnknownRowsWithoutWritingBusinessState() throws Exception {
        Path propertiesFile = Path.of(System.getProperty("fashion.rag.v11.fabric.properties",
                DEFAULT_PROPERTIES.toString()));
        Path datasetRoot = Path.of(System.getProperty("fashion.rag.v11.fabric.dataset",
                DEFAULT_DATASET.toString()));
        Path reviewedCandidates = Path.of(System.getProperty("fashion.rag.v11.fabric.review.candidates",
                DEFAULT_REVIEW_CANDIDATES.toString()));
        Path output = Path.of(System.getProperty("fashion.rag.v11.fabric.vision.output", DEFAULT_OUTPUT.toString()));
        Files.createDirectories(output);

        var clean = new CleanFashionDatasetAdapter(objectMapper).preflight(datasetRoot);
        assertThat(clean.ready()).as(clean.issues().toString()).isTrue();
        Set<String> reviewed = reviewedJobIds(reviewedCandidates);
        List<CleanFashionDatasetAdapter.ResolvedAsset> remaining = clean.items().stream()
                .filter(asset -> "UNKNOWN".equals(code(asset.metadata().path("fabricProperties").path("breathability").asText())))
                .filter(asset -> !reviewed.contains(asset.jobId()))
                .sorted(java.util.Comparator.comparing(CleanFashionDatasetAdapter.ResolvedAsset::jobId))
                .toList();
        assertThat(remaining).hasSize(36);

        Properties properties = loadProperties(propertiesFile);
        ChatCompletionsConnectionProperties connection = new ChatCompletionsConnectionProperties();
        connection.setBaseUrl(required(properties, "spring.ai.openai.base-url"));
        connection.setApiKey(required(properties, "spring.ai.openai.api-key"));
        AiProperties ai = new AiProperties();
        ai.setVisionModel(properties.getProperty("app.ai.vision-model", "qwen3.8-max"));
        ai.setVisionTimeout(java.time.Duration.ofSeconds(90));
        ai.setVisionMaxCompletionTokens(256);
        ai.setVisionReasoningEffort("none");
        ChatCompletionsVisionGateway gateway = new ChatCompletionsVisionGateway(
                objectMapper, connection, ai);

        List<Map<String, Object>> rows = new ArrayList<>();
        for (CleanFashionDatasetAdapter.ResolvedAsset asset : remaining) {
            rows.add(analyze(gateway, asset));
        }
        long high = rows.stream().filter(row -> "AUTO_HIGH_CANDIDATE".equals(row.get("reviewStatus"))).count();
        long human = rows.stream().filter(row -> "HUMAN_REVIEW_REQUIRED".equals(row.get("reviewStatus"))).count();
        long unavailable = rows.stream().filter(row -> "VISION_UNAVAILABLE".equals(row.get("reviewStatus"))).count();

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("version", "fashion-rag-v1.1-phase19-remaining-fabric-vision-triage-v1");
        report.put("generatedAt", Instant.now().toString());
        report.put("datasetRoot", datasetRoot.toAbsolutePath().normalize().toString());
        report.put("model", ai.getVisionModel());
        report.put("sourceUnknownBreathabilityCount", 70);
        report.put("manualReviewExcludedCount", reviewed.size());
        report.put("manualReviewExcludedUnknownCount", 34);
        report.put("remainingCount", remaining.size());
        report.put("autoHighCandidateCount", high);
        report.put("humanReviewRequiredCount", human);
        report.put("visionUnavailableCount", unavailable);
        report.put("writesPerformed", false);
        report.put("rows", rows);
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(
                output.resolve("remaining-unknown-breathability-vision-review.json").toFile(), report);
    }

    private Map<String, Object> analyze(ChatCompletionsVisionGateway gateway,
            CleanFashionDatasetAdapter.ResolvedAsset asset) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("jobId", asset.jobId());
        row.put("itemIndex", asset.itemIndex());
        row.put("categoryCode", asset.category());
        row.put("cutoutSha256", asset.cutoutSha256());
        row.put("displayName", asset.metadata().path("displayName").asText());
        row.put("sourceBreathability", "UNKNOWN");
        try {
            String response = gateway.inspect(prompt(asset), new AiImage("image/png",
                    Files.readAllBytes(asset.cutoutPath()), AiImage.Detail.LOW));
            JsonNode parsed = objectMapper.readTree(extractJson(response));
            String breathability = code(parsed.path("breathability").asText());
            double confidence = parsed.path("confidence").isNumber()
                    ? parsed.path("confidence").asDouble() : 0d;
            String evidence = parsed.path("evidence").asText("").strip();
            if (!BREATHABILITY.contains(breathability)) breathability = "UNKNOWN";
            boolean high = !"UNKNOWN".equals(breathability) && confidence >= 0.88d && evidence.length() >= 8;
            row.put("visionBreathability", breathability);
            row.put("visionConfidence", confidence);
            row.put("evidence", evidence);
            row.put("reviewStatus", high ? "AUTO_HIGH_CANDIDATE" : "HUMAN_REVIEW_REQUIRED");
            row.put("rawResponse", response.length() > 2_000 ? response.substring(0, 2_000) : response);
        } catch (Exception failure) {
            row.put("visionBreathability", "UNKNOWN");
            row.put("visionConfidence", 0d);
            row.put("evidence", "视觉模型未返回可审计结果");
            row.put("reviewStatus", "VISION_UNAVAILABLE");
            row.put("errorType", failure.getClass().getSimpleName());
            row.put("errorMessage", String.valueOf(failure.getMessage()));
        }
        return row;
    }

    private String prompt(CleanFashionDatasetAdapter.ResolvedAsset asset) {
        return "请只根据这张服装抠图判断透气性，不要根据季节、颜色、名称或类别猜测。"
                + "只返回一个JSON对象，不要Markdown："
                + "{\"breathability\":\"HIGH|MEDIUM|LOW|UNKNOWN\","
                + "\"confidence\":0到1之间的数字,\"evidence\":\"只写图中可见的织法、网眼、薄透或致密结构\"}。"
                + "如果图片无法可靠证明面料透气性，必须返回 UNKNOWN。当前图片类别是 " + asset.category() + "。";
    }

    private Set<String> reviewedJobIds(Path candidates) throws Exception {
        JsonNode root = objectMapper.readTree(Files.readString(candidates, StandardCharsets.UTF_8));
        Set<String> result = new LinkedHashSet<>();
        root.path("rows").forEach(row -> { String jobId = row.path("jobId").asText(""); if (!jobId.isBlank()) result.add(jobId); });
        return result;
    }

    private Properties loadProperties(Path path) throws Exception {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) { properties.load(reader); }
        return properties;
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
        return start >= 0 && end >= start ? value.substring(start, end + 1) : "{}";
    }
}
