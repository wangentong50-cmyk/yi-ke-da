package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Builds a fail-closed pending overlay from the completed visual triage report. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.fabric.review.reconcile", matches = "true")
class FashionFabricVisionOverlayPreflightTest {
    private static final Path DATASET = Path.of("D:/小红书/wet/纯净数据_20260801");
    private static final Path VISION_REPORT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/auto-vision/"
                    + "remaining-unknown-breathability-vision-review.json");
    private static final Path OUTPUT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/reconciliation");
    private static final Set<String> BREATHABILITY = Set.of("HIGH", "MEDIUM", "LOW");
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void createsPendingVisionOverlayWithoutWritingBusinessState() throws Exception {
        var clean = new CleanFashionDatasetAdapter(objectMapper).preflight(DATASET);
        assertThat(clean.ready()).as(clean.issues().toString()).isTrue();
        Map<String, CleanFashionDatasetAdapter.ResolvedAsset> byJob = clean.items().stream()
                .collect(java.util.stream.Collectors.toMap(CleanFashionDatasetAdapter.ResolvedAsset::jobId,
                        value -> value, (left, right) -> { throw new IllegalStateException("duplicate jobId"); }));
        JsonNode report = objectMapper.readTree(Files.readString(VISION_REPORT, StandardCharsets.UTF_8));
        List<JsonNode> rows = new ArrayList<>();
        report.path("rows").forEach(rows::add);
        assertThat(rows).hasSize(36);
        Set<String> jobIds = new LinkedHashSet<>();
        List<Map<String, Object>> pending = new ArrayList<>();
        List<Map<String, Object>> issues = new ArrayList<>();
        int humanReviewRequired = 0;
        for (JsonNode row : rows) {
            String jobId = row.path("jobId").asText();
            if (!jobIds.add(jobId)) {
                issues.add(issue(jobId, "DUPLICATE_VISION_JOB_ID"));
                continue;
            }
            CleanFashionDatasetAdapter.ResolvedAsset asset = byJob.get(jobId);
            String status = row.path("reviewStatus").asText();
            if (asset == null) {
                issues.add(issue(jobId, "JOB_ID_NOT_IN_CLEAN_DATASET"));
                continue;
            }
            if (!"UNKNOWN".equals(code(asset.metadata().path("fabricProperties")
                    .path("breathability").asText()))) {
                issues.add(issue(jobId, "SOURCE_NOT_UNKNOWN"));
            }
            if (asset.itemIndex() != row.path("itemIndex").asInt()
                    || !asset.category().equalsIgnoreCase(row.path("categoryCode").asText())
                    || !asset.cutoutSha256().equalsIgnoreCase(row.path("cutoutSha256").asText())) {
                issues.add(issue(jobId, "IDENTITY_OR_SHA_MISMATCH"));
            }
            if ("HUMAN_REVIEW_REQUIRED".equals(status)) {
                humanReviewRequired++;
                continue;
            }
            if (!"AUTO_HIGH_CANDIDATE".equals(status)) {
                issues.add(issue(jobId, "UNEXPECTED_VISION_STATUS"));
                continue;
            }
            String value = code(row.path("visionBreathability").asText());
            double confidence = row.path("visionConfidence").asDouble(0d);
            String evidence = row.path("evidence").asText("").strip();
            if (!BREATHABILITY.contains(value) || confidence < 0.88d || evidence.length() < 8) {
                issues.add(issue(jobId, "AUTO_CANDIDATE_NOT_HIGH_CONFIDENCE"));
                continue;
            }
            pending.add(overlayItem(row, asset, value, confidence, evidence));
        }
        assertThat(humanReviewRequired).isEqualTo(26);
        assertThat(pending).hasSize(10);
        assertThat(issues).isEmpty();
        Files.createDirectories(OUTPUT);

        Map<String, Object> overlay = new LinkedHashMap<>();
        overlay.put("version", "fashion-rag-v1.1-phase19-fabric-correction-overlay-vision-pending-v1");
        overlay.put("generatedAt", Instant.now().toString());
        overlay.put("status", "AUTO_PENDING_AUDIT");
        overlay.put("sourceVisionReport", VISION_REPORT.toAbsolutePath().normalize().toString());
        overlay.put("sourceVisionModel", report.path("model").asText());
        overlay.put("reviewSemantics", "vision output is a candidate only; human approval is required before write");
        overlay.put("reviewRowCount", rows.size());
        overlay.put("autoHighCandidateCount", pending.size());
        overlay.put("humanReviewRequiredCount", humanReviewRequired);
        overlay.put("writesPerformed", false);
        overlay.put("issues", issues);
        overlay.put("items", pending);
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(
                OUTPUT.resolve("fabric-correction-overlay-vision-pending.json").toFile(), overlay);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("version", "fashion-rag-v1.1-phase19-fabric-closeout-preflight-v2");
        summary.put("generatedAt", Instant.now().toString());
        summary.put("manualOverlay", "fabric-correction-overlay-manual.json");
        summary.put("visionPendingOverlay", "fabric-correction-overlay-vision-pending.json");
        summary.put("manualWritesPerformed", false);
        summary.put("visionWritesPerformed", false);
        summary.put("visionPendingCount", pending.size());
        summary.put("visionHumanReviewRequiredCount", humanReviewRequired);
        summary.put("readyForMySqlWrite", false);
        summary.put("reason", "vision candidates still require explicit human approval");
        summary.put("issues", issues);
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(
                OUTPUT.resolve("fabric-correction-closeout-preflight.json").toFile(), summary);
    }

    private Map<String, Object> overlayItem(JsonNode row, CleanFashionDatasetAdapter.ResolvedAsset asset,
            String value, double confidence, String evidence) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("correctionId", "PHASE19-VISION-" + row.path("jobId").asText());
        item.put("jobId", asset.jobId());
        item.put("itemIndex", asset.itemIndex());
        item.put("categoryCode", asset.category());
        item.put("cutoutSha256", asset.cutoutSha256());
        item.put("oldValues", Map.of("breathabilityCode", "UNKNOWN"));
        item.put("newValues", Map.of("breathabilityCode", value));
        item.put("trackedFields", List.of("breathabilityCode"));
        item.put("confidence", confidence);
        item.put("evidence", evidence);
        item.put("source", "qwen3.7-max-2026-06-08");
        item.put("status", "AUTO_PENDING_AUDIT");
        return item;
    }

    private static Map<String, Object> issue(String jobId, String code) {
        return Map.of("jobId", jobId, "code", code);
    }

    private static String code(String value) {
        return value == null ? "" : value.strip().toUpperCase().replace(' ', '_').replace('-', '_');
    }
}
