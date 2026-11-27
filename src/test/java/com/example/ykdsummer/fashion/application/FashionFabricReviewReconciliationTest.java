package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Reconciles the completed fabric workbook into a read-only, identity-safe overlay. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.fabric.review.reconcile", matches = "true")
class FashionFabricReviewReconciliationTest {
    private static final Path DEFAULT_DATASET = Path.of("D:/小红书/wet/纯净数据_20260801");
    private static final Path DEFAULT_WORKBOOK = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/review-assets/服装面料属性人工复评表-36条-待填写.xlsx");
    private static final Path DEFAULT_OUTPUT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/reconciliation");
    private static final Set<String> THICKNESS = Set.of("LIGHT", "MEDIUM", "HEAVY", "UNKNOWN");
    private static final Set<String> BREATHABILITY = Set.of("HIGH", "MEDIUM", "LOW", "UNKNOWN");
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final DataFormatter formatter = new DataFormatter();

    @Test
    void reconcilesCompletedReviewWithoutWritingBusinessState() throws Exception {
        Path datasetRoot = Path.of(System.getProperty("fashion.rag.v11.fabric.dataset",
                DEFAULT_DATASET.toString()));
        Path workbook = Path.of(System.getProperty("fashion.rag.v11.fabric.review.workbook",
                DEFAULT_WORKBOOK.toString()));
        Path output = Path.of(System.getProperty("fashion.rag.v11.fabric.review.reconciliation.output",
                DEFAULT_OUTPUT.toString()));
        Files.createDirectories(output);

        var clean = new CleanFashionDatasetAdapter(objectMapper).preflight(datasetRoot);
        assertThat(clean.ready()).as(clean.issues().toString()).isTrue();
        Map<String, CleanFashionDatasetAdapter.ResolvedAsset> byJob = clean.items().stream()
                .collect(java.util.stream.Collectors.toMap(CleanFashionDatasetAdapter.ResolvedAsset::jobId,
                        value -> value, (left, right) -> { throw new IllegalStateException("duplicate jobId"); },
                        TreeMap::new));
        List<ReviewRow> rows = read(workbook);
        assertThat(rows).hasSize(36);
        long inconsistent = rows.stream().filter(row -> row.consistent().equals("N")).count();
        assertThat(inconsistent)
                .as(rows.stream().filter(row -> !row.consistent().equals("Y"))
                        .map(row -> row.reviewRow() + ":" + row.jobId() + "=" + row.consistent())
                        .toList().toString())
                .isEqualTo(12);

        List<Map<String, Object>> issues = new ArrayList<>();
        Set<String> jobIds = new LinkedHashSet<>();
        List<Map<String, Object>> items = new ArrayList<>();
        long breathabilityChanges = 0;
        for (ReviewRow row : rows) {
            if (!jobIds.add(row.jobId())) issues.add(issue(row, "DUPLICATE_REVIEW_JOB_ID"));
            CleanFashionDatasetAdapter.ResolvedAsset asset = byJob.get(row.jobId());
            if (asset == null) { issues.add(issue(row, "JOB_ID_NOT_IN_CLEAN_DATASET")); continue; }
            JsonNode item = asset.metadata();
            JsonNode fabric = item.path("fabricProperties");
            String oldThickness = code(fabric.path("thickness").asText());
            String oldBreathability = code(fabric.path("breathability").asText());
            if (row.itemIndex() != asset.itemIndex() || !row.category().equalsIgnoreCase(asset.category())
                    || !row.sha256().equalsIgnoreCase(asset.cutoutSha256())) {
                issues.add(issue(row, "IDENTITY_OR_SHA_MISMATCH"));
            }
            if (!row.currentThickness().equals(oldThickness) || !row.currentBreathability().equals(oldBreathability)) {
                issues.add(issue(row, "WORKBOOK_OLD_VALUE_MISMATCH"));
            }
            if (!Set.of("Y", "N").contains(row.consistent())) issues.add(issue(row, "CONSISTENCY_VALUE_INVALID"));
            if (!THICKNESS.contains(row.manualThickness()) || !BREATHABILITY.contains(row.manualBreathability())) {
                issues.add(issue(row, "MANUAL_FABRIC_VALUE_INVALID"));
            }
            boolean thicknessChanged = !oldThickness.equals(row.manualThickness());
            boolean breathabilityChanged = !oldBreathability.equals(row.manualBreathability());
            if (breathabilityChanged) breathabilityChanges++;
            // The workbook's Y/N column is defined as thickness agreement only.
            if (row.consistent().equals("Y") && thicknessChanged) {
                issues.add(issue(row, "Y_WITH_THICKNESS_CHANGE"));
            }
            if (row.consistent().equals("N") && !thicknessChanged) {
                issues.add(issue(row, "N_WITHOUT_THICKNESS_CHANGE"));
            }
            if (thicknessChanged || breathabilityChanged) {
                List<String> tracked = new ArrayList<>();
                if (thicknessChanged) tracked.add("thicknessCode");
                if (breathabilityChanged) tracked.add("breathabilityCode");
                items.add(overlayItem(row, oldThickness, oldBreathability, tracked));
            }
        }
        String manifestSha = sha256(datasetRoot.resolve("metadata/穿搭图片标准化标注_纯净单品.json"));
        Map<String, Object> overlay = new LinkedHashMap<>();
        overlay.put("version", "fashion-rag-v1.1-phase19-fabric-correction-overlay-manual-v2");
        overlay.put("generatedAt", Instant.now().toString());
        overlay.put("status", issues.isEmpty() ? "APPROVED_PENDING_PREFLIGHT" : "BLOCKED");
        overlay.put("reviewSemantics", "consistency is thickness-only; breathability is an independent manual fact");
        overlay.put("sourceDatasetManifestSha256", manifestSha);
        overlay.put("sourceWorkbook", workbook.toAbsolutePath().normalize().toString());
        overlay.put("sourceWorkbookSha256", sha256(workbook));
        overlay.put("reviewRowCount", rows.size());
        overlay.put("consistentCount", rows.size() - inconsistent);
        overlay.put("inconsistentCount", inconsistent);
        overlay.put("correctionCount", items.size());
        overlay.put("breathabilityCorrectionCount", breathabilityChanges);
        overlay.put("writesPerformed", false);
        overlay.put("issues", issues);
        overlay.put("items", items);
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(
                output.resolve("fashion-rag-v1.1-phase19-fabric-correction-overlay.json").toFile(), overlay);

        Map<String, Object> preflight = new LinkedHashMap<>();
        preflight.put("version", "fashion-rag-v1.1-phase19-fabric-correction-preflight-manual-v2");
        preflight.put("generatedAt", Instant.now().toString());
        preflight.put("ready", issues.isEmpty());
        preflight.put("writesPerformed", false);
        preflight.put("reviewRowCount", rows.size());
        preflight.put("correctionCount", items.size());
        preflight.put("issues", issues);
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(
                output.resolve("fabric-correction-preflight.json").toFile(), preflight);

        objectMapper.writerWithDefaultPrettyPrinter().writeValue(
                output.resolve("fabric-correction-overlay-manual.json").toFile(), overlay);
        assertThat(items).isNotEmpty();
        assertThat(issues).isEmpty();
    }

    private List<ReviewRow> read(Path workbook) throws Exception {
        List<ReviewRow> rows = new ArrayList<>();
        try (XSSFWorkbook book = new XSSFWorkbook(Files.newInputStream(workbook))) {
            XSSFSheet sheet = book.getSheet("面料属性复评");
            assertThat(sheet).isNotNull();
            for (int index = 1; index <= sheet.getLastRowNum(); index++) {
                var row = sheet.getRow(index);
                if (row == null || cell(row, 2).isBlank()) continue;
                String jobId = cell(row, 2);
                rows.add(new ReviewRow(Integer.parseInt(cell(row, 0)), jobId, itemIndex(jobId), code(cell(row, 3)),
                        code(cell(row, 6)), code(cell(row, 7)),
                        code(cell(row, 13)), code(cell(row, 14)), cell(row, 15).strip().toUpperCase(), cell(row, 12),
                        cell(row, 16)));
            }
        }
        return rows;
    }

    private Map<String, Object> overlayItem(ReviewRow row, String oldThickness, String oldBreathability,
            List<String> tracked) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("correctionId", "PHASE19-FABRIC-" + "%03d".formatted(row.reviewRow()));
        value.put("reviewRow", row.reviewRow());
        value.put("jobId", row.jobId());
        value.put("itemIndex", row.itemIndex());
        value.put("categoryCode", row.category());
        value.put("cutoutSha256", row.sha256());
        value.put("oldValues", Map.of("thicknessCode", oldThickness, "breathabilityCode", oldBreathability));
        value.put("newValues", Map.of("thicknessCode", row.manualThickness(), "breathabilityCode", row.manualBreathability()));
        value.put("trackedFields", tracked);
        value.put("confidence", "HIGH");
        value.put("evidence", row.comment());
        value.put("status", "APPROVED_PENDING_PREFLIGHT");
        return value;
    }

    private static Map<String, Object> issue(ReviewRow row, String code) {
        return Map.of("reviewRow", row.reviewRow(), "jobId", row.jobId(), "code", code);
    }

    private String cell(org.apache.poi.ss.usermodel.Row row, int column) {
        return formatter.formatCellValue(row.getCell(column)).strip();
    }

    private static String code(String value) {
        return value == null ? "" : value.strip().toUpperCase().replace(' ', '_').replace('-', '_');
    }

    private static int itemIndex(String jobId) {
        String[] parts = jobId.split("_");
        if (parts.length < 2) throw new IllegalArgumentException("invalid jobId: " + jobId);
        return Integer.parseInt(parts[1]);
    }

    private static String sha256(Path file) throws Exception {
        return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(file)));
    }

    private record ReviewRow(int reviewRow, String jobId, int itemIndex, String category,
            String currentThickness, String currentBreathability, String manualThickness,
            String manualBreathability, String consistent, String sha256, String comment) { }
}
