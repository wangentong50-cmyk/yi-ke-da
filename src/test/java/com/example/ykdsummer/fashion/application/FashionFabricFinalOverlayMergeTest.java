package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Merges the three approved review batches into one identity-safe, write-gated overlay. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.fabric.final.merge", matches = "true")
class FashionFabricFinalOverlayMergeTest {
    private static final Path DATASET = Path.of("D:/小红书/wet/纯净数据_20260801");
    private static final Path OUTPUT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/reconciliation");
    private static final List<String> OVERLAYS = List.of(
            "fabric-correction-overlay-manual.json",
            "fabric-correction-overlay-vision-approved.json",
            "fabric-correction-overlay-vision-conflict-approved.json");
    private static final List<String> NAME_REPORTS = List.of(
            "fashion-reference-name-correction-candidates.json",
            "fashion-reference-name-correction-candidates-vision.json");
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void mergesSeventyApprovedFactsWithNoDuplicateIdentity() throws Exception {
        var clean = new CleanFashionDatasetAdapter(objectMapper).preflight(DATASET);
        assertThat(clean.ready()).as(clean.issues().toString()).isTrue();
        Map<String, CleanFashionDatasetAdapter.ResolvedAsset> byJob = clean.items().stream()
                .collect(java.util.stream.Collectors.toMap(CleanFashionDatasetAdapter.ResolvedAsset::jobId,
                        value -> value, (left, right) -> { throw new IllegalStateException("duplicate jobId"); },
                        TreeMap::new));
        List<Map<String, Object>> items = new ArrayList<>();
        List<Map<String, Object>> issues = new ArrayList<>();
        Set<String> jobIds = new LinkedHashSet<>();
        for (String file : OVERLAYS) {
            JsonNode root = objectMapper.readTree(Files.readString(OUTPUT.resolve(file), StandardCharsets.UTF_8));
            assertThat(root.path("writesPerformed").asBoolean(true)).isFalse();
            root.path("items").forEach(node -> {
                String jobId = node.path("jobId").asText();
                CleanFashionDatasetAdapter.ResolvedAsset asset = byJob.get(jobId);
                if (!jobIds.add(jobId)) { issues.add(issue(jobId, "DUPLICATE_FINAL_OVERLAY_JOB_ID")); return; }
                if (asset == null) { issues.add(issue(jobId, "JOB_ID_NOT_IN_CLEAN_DATASET")); return; }
                if (asset.itemIndex() != node.path("itemIndex").asInt()
                        || !asset.category().equalsIgnoreCase(node.path("categoryCode").asText())
                        || !asset.cutoutSha256().equalsIgnoreCase(node.path("cutoutSha256").asText())) {
                    issues.add(issue(jobId, "IDENTITY_OR_SHA_MISMATCH"));
                }
                String old = node.path("oldValues").path("breathabilityCode").asText();
                String source = asset.metadata().path("fabricProperties").path("breathability").asText();
                if (!"UNKNOWN".equalsIgnoreCase(old) || !"UNKNOWN".equalsIgnoreCase(source)) {
                    issues.add(issue(jobId, "SOURCE_OLD_VALUE_NOT_UNKNOWN"));
                }
                items.add(objectMapper.convertValue(node, Map.class));
            });
        }
        assertThat(items).hasSize(70);
        assertThat(jobIds).hasSize(70);
        assertThat(issues).isEmpty();
        items.sort(Comparator.comparing(value -> String.valueOf(value.get("jobId"))));
        Files.createDirectories(OUTPUT);
        Map<String, Object> merged = new LinkedHashMap<>();
        merged.put("version", "fashion-rag-v1.1-phase19-fabric-correction-overlay-final-v1");
        merged.put("generatedAt", Instant.now().toString());
        merged.put("status", "APPROVED_PENDING_PREFLIGHT");
        merged.put("datasetRoot", DATASET.toAbsolutePath().normalize().toString());
        merged.put("scope", "70 UNKNOWN breathability facts only; existing 569 known facts untouched");
        merged.put("sourceBatches", OVERLAYS);
        merged.put("correctionCount", items.size());
        merged.put("writesPerformed", false);
        merged.put("readyForMySqlWrite", false);
        merged.put("issues", issues);
        merged.put("items", items);
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(
                OUTPUT.resolve("fabric-correction-overlay-final-70.json").toFile(), merged);

        List<Map<String, Object>> names = new ArrayList<>();
        Set<String> nameKeys = new LinkedHashSet<>();
        for (String file : NAME_REPORTS) {
            JsonNode root = objectMapper.readTree(Files.readString(OUTPUT.resolve(file), StandardCharsets.UTF_8));
            root.path("items").forEach(node -> {
                String key = node.path("jobId").asText() + ":" + node.path("reviewRow").asText();
                if (nameKeys.add(key)) names.add(objectMapper.convertValue(node, Map.class));
            });
        }
        names.sort(Comparator.comparing(value -> String.valueOf(value.get("jobId"))));
        Map<String, Object> nameReport = new LinkedHashMap<>();
        nameReport.put("version", "fashion-rag-v1.1-phase19-name-correction-candidates-final-v1");
        nameReport.put("generatedAt", Instant.now().toString());
        nameReport.put("status", "HUMAN_NAME_REVIEW_REQUIRED");
        nameReport.put("candidateCount", names.size());
        nameReport.put("writesPerformed", false);
        nameReport.put("items", names);
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(
                OUTPUT.resolve("fashion-reference-name-correction-candidates-final.json").toFile(), nameReport);
    }

    private static Map<String, Object> issue(String jobId, String code) {
        return Map.of("jobId", jobId, "code", code);
    }
}
