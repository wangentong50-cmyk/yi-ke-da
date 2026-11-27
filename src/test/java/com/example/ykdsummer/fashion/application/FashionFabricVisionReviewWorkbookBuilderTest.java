package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFClientAnchor;
import org.apache.poi.xssf.usermodel.XSSFDrawing;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Builds the bounded manual gate for high-confidence visual fabric candidates. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.fabric.vision.review.build", matches = "true")
class FashionFabricVisionReviewWorkbookBuilderTest {
    private static final Path DATASET = Path.of("D:/小红书/wet/纯净数据_20260801");
    private static final Path REPORT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/auto-vision/"
                    + "remaining-unknown-breathability-vision-review.json");
    private static final Path OUTPUT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/review-assets");
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void buildsTenRowVisualCandidateWorkbookWithRealCutouts() throws Exception {
        var clean = new CleanFashionDatasetAdapter(objectMapper).preflight(DATASET);
        assertThat(clean.ready()).as(clean.issues().toString()).isTrue();
        Map<String, CleanFashionDatasetAdapter.ResolvedAsset> byJob = clean.items().stream()
                .collect(java.util.stream.Collectors.toMap(CleanFashionDatasetAdapter.ResolvedAsset::jobId,
                        value -> value));
        JsonNode report = objectMapper.readTree(Files.readString(REPORT, StandardCharsets.UTF_8));
        List<JsonNode> selected = new ArrayList<>();
        report.path("rows").forEach(row -> {
            if ("AUTO_HIGH_CANDIDATE".equals(row.path("reviewStatus").asText())) selected.add(row);
        });
        selected.sort(Comparator.comparing(row -> row.path("jobId").asText()));
        assertThat(selected).hasSize(10);
        List<ReviewRow> rows = new ArrayList<>();
        for (JsonNode row : selected) {
            CleanFashionDatasetAdapter.ResolvedAsset asset = byJob.get(row.path("jobId").asText());
            assertThat(asset).isNotNull();
            assertThat(asset.cutoutSha256()).isEqualToIgnoringCase(row.path("cutoutSha256").asText());
            rows.add(new ReviewRow(asset, row.path("visionBreathability").asText(),
                    row.path("visionConfidence").asDouble(), row.path("evidence").asText()));
        }
        Files.createDirectories(OUTPUT);
        Path workbookPath = OUTPUT.resolve("服装面料属性视觉候选复评表-10条-待填写.xlsx");
        writeWorkbook(workbookPath, rows);
        try (XSSFWorkbook verified = new XSSFWorkbook(Files.newInputStream(workbookPath))) {
            XSSFSheet sheet = verified.getSheet("视觉候选复评");
            assertThat(sheet).isNotNull();
            assertThat(sheet.getLastRowNum()).isEqualTo(10);
            assertThat(sheet.getDrawingPatriarch().getShapes()).hasSize(10);
        }
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("version", "fashion-rag-v1.1-phase19-fabric-vision-review-v1");
        manifest.put("generatedAt", Instant.now().toString());
        manifest.put("sourceVisionReport", REPORT.toAbsolutePath().normalize().toString());
        manifest.put("reviewCount", rows.size());
        manifest.put("instructions", List.of(
                "只根据真实切图复核透气性，不根据颜色、季节或名称猜测",
                "人工确认只能填 HIGH / MEDIUM / LOW / UNKNOWN",
                "采纳填 Y；不采纳或看不清填 N，并在备注说明",
                "本表只审核视觉候选，不修改原始 JSON 或数据库"));
        manifest.put("writesPerformed", false);
        manifest.put("rows", rows.stream().map(ReviewRow::toManifest).toList());
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(
                OUTPUT.resolve("fabric-vision-review-candidates-10.json").toFile(), manifest);
    }

    private void writeWorkbook(Path output, List<ReviewRow> rows) throws Exception {
        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            XSSFSheet instructions = workbook.createSheet("填写说明");
            instructions.setColumnWidth(0, 28 * 256);
            instructions.setColumnWidth(1, 100 * 256);
            String[][] notes = {
                    {"目标", "只复核视觉模型给出的 10 条透气性候选；不评价检索相关性。"},
                    {"人工确认", "填 HIGH / MEDIUM / LOW / UNKNOWN；无法可靠判断就填 UNKNOWN。"},
                    {"是否采纳", "人工确认与视觉候选一致且有依据填 Y；否则填 N。"},
                    {"备注", "写可见依据，如明显网眼、薄透、致密斜纹或无法判断。"},
                    {"安全边界", "本表回收后只形成待批准 overlay，仍需身份/SHA 对账后才允许写库。"}
            };
            for (int i = 0; i < notes.length; i++) {
                var row = instructions.createRow(i);
                row.createCell(0).setCellValue(notes[i][0]);
                row.createCell(1).setCellValue(notes[i][1]);
            }
            XSSFSheet sheet = workbook.createSheet("视觉候选复评");
            String[] headers = {"序号", "真实切图", "jobId", "大类", "当前名称", "当前透气性",
                    "视觉候选", "视觉置信度", "视觉依据", "人工确认", "是否采纳(Y/N)", "人工备注", "切图SHA-256"};
            CellStyle header = headerStyle(workbook);
            var headerRow = sheet.createRow(0);
            headerRow.setHeightInPoints(30);
            for (int i = 0; i < headers.length; i++) {
                Cell cell = headerRow.createCell(i);
                cell.setCellValue(headers[i]);
                cell.setCellStyle(header);
            }
            XSSFDrawing drawing = sheet.createDrawingPatriarch();
            CellStyle body = bodyStyle(workbook);
            for (int i = 0; i < rows.size(); i++) {
                ReviewRow value = rows.get(i);
                var row = sheet.createRow(i + 1);
                row.setHeightInPoints(98);
                Object[] values = {i + 1, "", value.asset().jobId(), value.asset().category(),
                        value.asset().metadata().path("displayName").asText(), "UNKNOWN", value.candidate(),
                        value.confidence(), value.evidence(), "", "", "", value.asset().cutoutSha256()};
                for (int c = 0; c < values.length; c++) {
                    Cell cell = row.createCell(c);
                    if (values[c] instanceof Number n) cell.setCellValue(n.doubleValue());
                    else cell.setCellValue(String.valueOf(values[c]));
                    cell.setCellStyle(body);
                }
                int picture = workbook.addPicture(Files.readAllBytes(value.asset().cutoutPath()),
                        XSSFWorkbook.PICTURE_TYPE_PNG);
                XSSFClientAnchor anchor = new XSSFClientAnchor(5_000, 5_000, -5_000, -5_000,
                        1, i + 1, 2, i + 2);
                anchor.setAnchorType(org.apache.poi.ss.usermodel.ClientAnchor.AnchorType.MOVE_AND_RESIZE);
                drawing.createPicture(anchor, picture);
            }
            int[] widths = {7, 18, 20, 13, 28, 15, 15, 14, 52, 15, 18, 42, 66};
            for (int i = 0; i < widths.length; i++) sheet.setColumnWidth(i, widths[i] * 256);
            sheet.createFreezePane(0, 1);
            sheet.setAutoFilter(new CellRangeAddress(0, rows.size(), 0, headers.length - 1));
            try (OutputStream stream = Files.newOutputStream(output)) { workbook.write(stream); }
        }
    }

    private CellStyle headerStyle(XSSFWorkbook workbook) {
        CellStyle style = workbook.createCellStyle();
        style.setFillForegroundColor(IndexedColors.DARK_TEAL.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        Font font = workbook.createFont();
        font.setBold(true);
        font.setColor(IndexedColors.WHITE.getIndex());
        style.setFont(font);
        style.setAlignment(HorizontalAlignment.CENTER);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        return style;
    }

    private CellStyle bodyStyle(XSSFWorkbook workbook) {
        CellStyle style = workbook.createCellStyle();
        style.setWrapText(true);
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        style.setBorderBottom(BorderStyle.THIN);
        return style;
    }

    private record ReviewRow(CleanFashionDatasetAdapter.ResolvedAsset asset, String candidate,
            double confidence, String evidence) {
        Map<String, Object> toManifest() {
            return Map.of("jobId", asset.jobId(), "itemIndex", asset.itemIndex(), "categoryCode", asset.category(),
                    "candidate", candidate, "confidence", confidence, "evidence", evidence,
                    "cutoutSha256", asset.cutoutSha256(), "cutoutPath", asset.cutoutPath().toString());
        }
    }
}
