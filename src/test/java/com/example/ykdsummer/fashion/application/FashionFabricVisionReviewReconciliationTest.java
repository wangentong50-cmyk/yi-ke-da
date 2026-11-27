package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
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

/** Reconciles the completed 10-row visual candidate review without writing business state. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.fabric.review10.reconcile", matches = "true")
class FashionFabricVisionReviewReconciliationTest {
    private static final Path DATASET = Path.of("D:/小红书/wet/纯净数据_20260801");
    private static final Path WORKBOOK = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/review-assets/"
                    + "服装面料属性视觉候选复评表-10条-待填写.xlsx");
    private static final Path OUTPUT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/reconciliation");
    private static final Set<String> VALUES = Set.of("HIGH", "MEDIUM", "LOW", "UNKNOWN");
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final DataFormatter formatter = new DataFormatter();

    @Test
    void reconcilesAcceptedTenRowReviewWithIdentityAndShaChecks() throws Exception {
        var clean = new CleanFashionDatasetAdapter(objectMapper).preflight(DATASET);
        assertThat(clean.ready()).as(clean.issues().toString()).isTrue();
        Map<String, CleanFashionDatasetAdapter.ResolvedAsset> byJob = clean.items().stream()
                .collect(java.util.stream.Collectors.toMap(CleanFashionDatasetAdapter.ResolvedAsset::jobId,
                        value -> value, (left, right) -> { throw new IllegalStateException("duplicate jobId"); },
                        TreeMap::new));
        List<ReviewRow> rows = read(WORKBOOK);
        assertThat(rows).hasSize(10);
        List<Map<String, Object>> issues = new ArrayList<>();
        Set<String> jobIds = new LinkedHashSet<>();
        List<Map<String, Object>> items = new ArrayList<>();
        List<Map<String, Object>> names = new ArrayList<>();
        for (ReviewRow row : rows) {
            if (!jobIds.add(row.jobId())) { issues.add(issue(row, "DUPLICATE_REVIEW_JOB_ID")); continue; }
            CleanFashionDatasetAdapter.ResolvedAsset asset = byJob.get(row.jobId());
            if (asset == null) { issues.add(issue(row, "JOB_ID_NOT_IN_CLEAN_DATASET")); continue; }
            String old = code(asset.metadata().path("fabricProperties").path("breathability").asText());
            if (asset.itemIndex() != row.itemIndex() || !asset.category().equalsIgnoreCase(row.category())
                    || !asset.cutoutSha256().equalsIgnoreCase(row.sha256())) issues.add(issue(row, "IDENTITY_OR_SHA_MISMATCH"));
            if (!"UNKNOWN".equals(old) || !"UNKNOWN".equals(row.currentBreathability())) issues.add(issue(row, "SOURCE_BREATHABILITY_NOT_UNKNOWN"));
            if (!VALUES.contains(row.manualBreathability())) issues.add(issue(row, "MANUAL_BREATHABILITY_INVALID"));
            if (!Set.of("Y", "N").contains(row.accepted())) issues.add(issue(row, "ACCEPT_VALUE_INVALID"));
            if ("Y".equals(row.accepted()) && !row.candidate().equals(row.manualBreathability())) {
                issues.add(issue(row, "ACCEPTED_MODEL_CANDIDATE_MISMATCH"));
            }
            if ("N".equals(row.accepted()) && row.candidate().equals(row.manualBreathability())) {
                issues.add(issue(row, "REJECTED_MATCHING_MODEL_CANDIDATE"));
            }
            items.add(item(row, asset));
            if (row.comment().contains("名称") || row.comment().contains("实为")) names.add(name(row, asset));
        }
        assertThat(issues).isEmpty();
        Files.createDirectories(OUTPUT);
        Map<String, Object> overlay = new LinkedHashMap<>();
        overlay.put("version", "fashion-rag-v1.1-phase19-fabric-correction-overlay-vision-approved-v1");
        overlay.put("generatedAt", Instant.now().toString());
        overlay.put("status", "APPROVED_PENDING_PREFLIGHT");
        overlay.put("sourceWorkbook", WORKBOOK.toAbsolutePath().normalize().toString());
        overlay.put("sourceWorkbookSha256", sha256(WORKBOOK));
        overlay.put("reviewSemantics", "N rejects the visual candidate; the manually confirmed value remains the approved fact candidate");
        overlay.put("reviewRowCount", rows.size());
        overlay.put("correctionCount", items.size());
        overlay.put("writesPerformed", false);
        overlay.put("issues", issues);
        overlay.put("items", items);
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(
                OUTPUT.resolve("fabric-correction-overlay-vision-approved.json").toFile(), overlay);
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("version", "fashion-rag-v1.1-phase19-vision-review-reconciliation-v1");
        report.put("generatedAt", Instant.now().toString());
        report.put("reviewRows", rows.size());
        report.put("manualFactRows", rows.size());
        report.put("modelCandidateAcceptedRows", rows.stream().filter(row -> "Y".equals(row.accepted())).count());
        report.put("modelCandidateRejectedRows", rows.stream().filter(row -> "N".equals(row.accepted())).count());
        report.put("nameCandidateCount", names.size());
        report.put("readyForMySqlWrite", false);
        report.put("writesPerformed", false);
        report.put("issues", issues);
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(
                OUTPUT.resolve("fabric-vision-review-reconciliation.json").toFile(), report);
        Map<String, Object> nameReport = new LinkedHashMap<>();
        nameReport.put("version", "fashion-rag-v1.1-phase19-name-correction-candidates-vision-v1");
        nameReport.put("generatedAt", Instant.now().toString());
        nameReport.put("status", "HUMAN_NAME_REVIEW_REQUIRED");
        nameReport.put("writesPerformed", false);
        nameReport.put("candidateCount", names.size());
        nameReport.put("items", names);
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(
                OUTPUT.resolve("fashion-reference-name-correction-candidates-vision.json").toFile(), nameReport);
    }

    private List<ReviewRow> read(Path workbook) throws Exception {
        List<ReviewRow> rows = new ArrayList<>();
        try (XSSFWorkbook book = new XSSFWorkbook(Files.newInputStream(workbook))) {
            XSSFSheet sheet = book.getSheet("视觉候选复评");
            assertThat(sheet).isNotNull();
            for (int index = 1; index <= sheet.getLastRowNum(); index++) {
                var row = sheet.getRow(index);
                if (row == null || cell(row, 2).isBlank()) continue;
                rows.add(new ReviewRow(Integer.parseInt(cell(row, 0)), cell(row, 2), itemIndex(cell(row, 2)),
                        code(cell(row, 3)), code(cell(row, 5)), code(cell(row, 6)), code(cell(row, 9)), cell(row, 10).strip().toUpperCase(),
                        cell(row, 12), cell(row, 11)));
            }
        }
        return rows;
    }

    private Map<String, Object> item(ReviewRow row, CleanFashionDatasetAdapter.ResolvedAsset asset) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("correctionId", "PHASE19-VISION-APPROVED-" + "%03d".formatted(row.reviewRow()));
        item.put("reviewRow", row.reviewRow());
        item.put("jobId", row.jobId());
        item.put("itemIndex", asset.itemIndex());
        item.put("categoryCode", asset.category());
        item.put("cutoutSha256", asset.cutoutSha256());
        item.put("oldValues", Map.of("breathabilityCode", "UNKNOWN"));
        item.put("newValues", Map.of("breathabilityCode", row.manualBreathability()));
        item.put("trackedFields", List.of("breathabilityCode"));
        item.put("confidence", "HIGH");
        item.put("evidence", row.comment());
        item.put("source", row.candidate().equals(row.manualBreathability())
                ? "human_review_of_visual_candidate" : "human_override_of_visual_candidate");
        item.put("status", "APPROVED_PENDING_PREFLIGHT");
        return item;
    }

    private static Map<String, Object> name(ReviewRow row, CleanFashionDatasetAdapter.ResolvedAsset asset) {
        return Map.of("reviewRow", row.reviewRow(), "jobId", row.jobId(), "itemIndex", asset.itemIndex(),
                "categoryCode", asset.category(), "currentDisplayName", asset.metadata().path("displayName").asText(),
                "proposedDisplayName", "", "evidence", row.comment(), "cutoutSha256", asset.cutoutSha256(),
                "status", "HUMAN_NAME_REVIEW_REQUIRED");
    }

    private String cell(org.apache.poi.ss.usermodel.Row row, int column) { return formatter.formatCellValue(row.getCell(column)).strip(); }
    private static Map<String, Object> issue(ReviewRow row, String code) {
        return Map.of("reviewRow", row.reviewRow(), "jobId", row.jobId(), "code", code,
                "candidate", row.candidate(), "manualBreathability", row.manualBreathability(), "accepted", row.accepted());
    }
    private static int itemIndex(String jobId) { return Integer.parseInt(jobId.split("_")[1]); }
    private static String code(String value) { return value == null ? "" : value.strip().toUpperCase().replace(' ', '_').replace('-', '_'); }
    private static String sha256(Path file) throws Exception { return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))); }

    private record ReviewRow(int reviewRow, String jobId, int itemIndex, String category,
            String currentBreathability, String candidate, String manualBreathability,
            String accepted, String sha256, String comment) { }
}
