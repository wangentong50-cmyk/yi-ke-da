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

/** Builds a manual gate for rows where strict and permissive visual passes disagree. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.fabric.vision.conflict.build", matches = "true")
class FashionFabricVisionConflictReviewWorkbookBuilderTest {
    private static final Path DATASET = Path.of("D:/小红书/wet/纯净数据_20260801");
    private static final Path FIRST_REPORT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/auto-vision/"
                    + "remaining-unknown-breathability-vision-review.json");
    private static final Path SECOND_REPORT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/auto-vision-pass2/"
                    + "remaining-unknown-breathability-vision-review-pass2.json");
    private static final Path OUTPUT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/review-assets");
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void buildsConflictReviewWorkbookWithRealCutouts() throws Exception {
        var clean = new CleanFashionDatasetAdapter(objectMapper).preflight(DATASET);
        assertThat(clean.ready()).as(clean.issues().toString()).isTrue();
        Map<String, CleanFashionDatasetAdapter.ResolvedAsset> byJob = clean.items().stream()
                .collect(java.util.stream.Collectors.toMap(CleanFashionDatasetAdapter.ResolvedAsset::jobId, value -> value));
        JsonNode first = objectMapper.readTree(Files.readString(FIRST_REPORT, StandardCharsets.UTF_8));
        JsonNode second = objectMapper.readTree(Files.readString(SECOND_REPORT, StandardCharsets.UTF_8));
        Map<String, JsonNode> firstByJob = new LinkedHashMap<>();
        first.path("rows").forEach(row -> firstByJob.put(row.path("jobId").asText(), row));
        List<ReviewRow> rows = new ArrayList<>();
        second.path("rows").forEach(row -> {
            CleanFashionDatasetAdapter.ResolvedAsset asset = byJob.get(row.path("jobId").asText());
            JsonNode strict = firstByJob.get(row.path("jobId").asText());
            if (asset != null && strict != null) rows.add(new ReviewRow(asset,
                    strict.path("visionBreathability").asText("UNKNOWN"),
                    row.path("visionBreathability").asText("UNKNOWN"),
                    row.path("visionConfidence").asDouble(0d), row.path("evidence").asText("")));
        });
        rows.sort(Comparator.comparing(value -> value.asset().jobId()));
        assertThat(rows).hasSize(26);
        Files.createDirectories(OUTPUT);
        Path workbookPath = OUTPUT.resolve("服装面料属性视觉冲突复评表-26条-待填写.xlsx");
        writeWorkbook(workbookPath, rows);
        try (XSSFWorkbook verified = new XSSFWorkbook(Files.newInputStream(workbookPath))) {
            XSSFSheet sheet = verified.getSheet("视觉冲突复评");
            assertThat(sheet).isNotNull();
            assertThat(sheet.getLastRowNum()).isEqualTo(26);
            assertThat(sheet.getDrawingPatriarch().getShapes()).hasSize(26);
        }
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("version", "fashion-rag-v1.1-phase19-fabric-vision-conflict-review-v1");
        manifest.put("generatedAt", Instant.now().toString());
        manifest.put("strictReport", FIRST_REPORT.toAbsolutePath().normalize().toString());
        manifest.put("permissiveReport", SECOND_REPORT.toAbsolutePath().normalize().toString());
        manifest.put("reviewCount", rows.size());
        manifest.put("writesPerformed", false);
        manifest.put("instructions", List.of(
                "第一轮为 21 条 UNKNOWN、4 条低置信 MEDIUM、1 条低置信 LOW；第二轮 26 条均为 MEDIUM",
                "两轮结果仅用于对比，不代表数据库事实",
                "人工确认填 HIGH / MEDIUM / LOW / UNKNOWN",
                "无法可靠判断时填 UNKNOWN；是否采纳填 Y/N",
                "本表回收后仍需身份/SHA 对账，不直接修改原始数据"));
        manifest.put("rows", rows.stream().map(ReviewRow::toManifest).toList());
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(
                OUTPUT.resolve("fabric-vision-conflict-review-candidates-26.json").toFile(), manifest);
    }

    private void writeWorkbook(Path output, List<ReviewRow> rows) throws Exception {
        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            XSSFSheet instructions = workbook.createSheet("填写说明");
            instructions.setColumnWidth(0, 28 * 256);
            instructions.setColumnWidth(1, 100 * 256);
            String[][] notes = {
                    {"目标", "只复核第一轮和第二轮视觉判断不一致的 26 条透气性属性。"},
                    {"为什么需要人工", "第一轮为21条UNKNOWN、4条低置信MEDIUM、1条低置信LOW；第二轮26条均为MEDIUM，说明提示词存在偏置，不能直接采纳。"},
                    {"人工确认", "填 HIGH / MEDIUM / LOW / UNKNOWN；完全看不清时填 UNKNOWN。"},
                    {"是否采纳", "确认人工值有图像依据填 Y，否则填 N。"},
                    {"安全边界", "本表只是形成待批准 overlay，不会修改原始 JSON、MySQL 或 Qdrant。"}
            };
            for (int i = 0; i < notes.length; i++) {
                var row = instructions.createRow(i);
                row.createCell(0).setCellValue(notes[i][0]);
                row.createCell(1).setCellValue(notes[i][1]);
            }
            XSSFSheet sheet = workbook.createSheet("视觉冲突复评");
            String[] headers = {"序号", "真实切图", "jobId", "大类", "当前名称", "当前透气性",
                    "第一轮判断", "第二轮候选", "第二轮置信度", "第二轮依据", "人工确认", "是否采纳(Y/N)", "人工备注", "切图SHA-256"};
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
                row.setHeightInPoints(100);
                Object[] values = {i + 1, "", value.asset().jobId(), value.asset().category(),
                        value.asset().metadata().path("displayName").asText(), "UNKNOWN", value.first(),
                        value.second(), value.confidence(), value.evidence(), "", "", "", value.asset().cutoutSha256()};
                for (int c = 0; c < values.length; c++) {
                    Cell cell = row.createCell(c);
                    if (values[c] instanceof Number n) cell.setCellValue(n.doubleValue());
                    else cell.setCellValue(String.valueOf(values[c]));
                    cell.setCellStyle(body);
                }
                int picture = workbook.addPicture(Files.readAllBytes(value.asset().cutoutPath()), XSSFWorkbook.PICTURE_TYPE_PNG);
                XSSFClientAnchor anchor = new XSSFClientAnchor(5_000, 5_000, -5_000, -5_000,
                        1, i + 1, 2, i + 2);
                anchor.setAnchorType(org.apache.poi.ss.usermodel.ClientAnchor.AnchorType.MOVE_AND_RESIZE);
                drawing.createPicture(anchor, picture);
            }
            int[] widths = {7, 18, 20, 13, 28, 15, 14, 15, 14, 52, 15, 18, 42, 66};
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

    private record ReviewRow(CleanFashionDatasetAdapter.ResolvedAsset asset, String first, String second,
            double confidence, String evidence) {
        Map<String, Object> toManifest() {
            return Map.of("jobId", asset.jobId(), "itemIndex", asset.itemIndex(), "categoryCode", asset.category(),
                    "firstPass", first, "secondPass", second, "confidence", confidence, "evidence", evidence,
                    "cutoutSha256", asset.cutoutSha256(), "cutoutPath", asset.cutoutPath().toString());
        }
    }
}
