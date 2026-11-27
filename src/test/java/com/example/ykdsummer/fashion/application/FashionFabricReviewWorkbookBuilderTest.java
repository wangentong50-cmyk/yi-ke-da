package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.OutputStream;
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

/** Builds the bounded human review set for Stage C fabric facts. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.fabric.review.build", matches = "true")
class FashionFabricReviewWorkbookBuilderTest {
    private static final Path DEFAULT_DATASET = Path.of("D:/小红书/wet/纯净数据_20260801");
    private static final Path DEFAULT_OUTPUT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/review-assets");
    private static final int REVIEW_COUNT = 36;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void buildsDeterministicRiskStratifiedWorkbookWithRealCutouts() throws Exception {
        Path datasetRoot = Path.of(System.getProperty("fashion.rag.v11.fabric.dataset",
                DEFAULT_DATASET.toString()));
        Path output = Path.of(System.getProperty("fashion.rag.v11.fabric.review.output",
                DEFAULT_OUTPUT.toString()));
        Files.createDirectories(output);

        var clean = new CleanFashionDatasetAdapter(objectMapper).preflight(datasetRoot);
        assertThat(clean.ready()).as(clean.issues().toString()).isTrue();
        List<ReviewRow> selected = select(clean.items());
        assertThat(selected).hasSize(REVIEW_COUNT);

        Path workbookPath = output.resolve("服装面料属性人工复评表-36条-待填写.xlsx");
        writeWorkbook(workbookPath, selected);
        try (XSSFWorkbook verified = new XSSFWorkbook(Files.newInputStream(workbookPath))) {
            XSSFSheet sheet = verified.getSheet("面料属性复评");
            assertThat(sheet).isNotNull();
            assertThat(sheet.getLastRowNum()).isEqualTo(REVIEW_COUNT);
            assertThat(sheet.getDrawingPatriarch().getShapes()).hasSize(REVIEW_COUNT);
        }

        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("version", "fashion-rag-v1.1-phase19-fabric-review-v1");
        manifest.put("generatedAt", Instant.now().toString());
        manifest.put("datasetRoot", datasetRoot.toAbsolutePath().normalize().toString());
        manifest.put("reviewCount", selected.size());
        manifest.put("selectionPolicy", List.of(
                "all OUTERWEAR rows with UNKNOWN breathability or MEDIUM thickness",
                "8 lowest-confidence UNKNOWN-breathability TOP rows",
                "8 lowest-confidence UNKNOWN-breathability BOTTOM rows",
                "3 lowest-confidence MEDIUM-thickness known-breathability TOP rows",
                "3 lowest-confidence MEDIUM-thickness known-breathability BOTTOM rows",
                "deterministic risk fill to 36 without duplicate jobId"));
        manifest.put("writesPerformed", false);
        manifest.put("rows", selected);
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(
                output.resolve("fabric-review-candidates-36.json").toFile(), manifest);
    }

    private List<ReviewRow> select(List<CleanFashionDatasetAdapter.ResolvedAsset> assets) {
        List<ReviewRow> rows = assets.stream().map(this::reviewRow).toList();
        Set<String> selected = new LinkedHashSet<>();
        rows.stream().filter(row -> row.categoryCode().equals("OUTERWEAR")
                && (row.breathability().equals("UNKNOWN") || row.thickness().equals("MEDIUM")))
                .sorted(riskOrder()).forEach(row -> selected.add(row.jobId()));
        add(rows, selected, "TOP", "UNKNOWN", null, 8);
        add(rows, selected, "BOTTOM", "UNKNOWN", null, 8);
        add(rows, selected, "TOP", null, "MEDIUM", 3);
        add(rows, selected, "BOTTOM", null, "MEDIUM", 3);
        rows.stream().filter(this::isRisk).sorted(riskOrder()).forEach(row -> {
            if (selected.size() < REVIEW_COUNT) selected.add(row.jobId());
        });
        return selected.stream().limit(REVIEW_COUNT)
                .map(jobId -> rows.stream().filter(row -> row.jobId().equals(jobId)).findFirst().orElseThrow())
                .toList();
    }

    private void add(List<ReviewRow> rows, Set<String> selected, String category, String breathability,
            String thickness, int count) {
        rows.stream().filter(row -> row.categoryCode().equals(category))
                .filter(row -> breathability == null || row.breathability().equals(breathability))
                .filter(row -> thickness == null || row.thickness().equals(thickness))
                .filter(row -> !selected.contains(row.jobId())).sorted(riskOrder()).limit(count)
                .forEach(row -> selected.add(row.jobId()));
    }

    private boolean isRisk(ReviewRow row) {
        return row.breathability().equals("UNKNOWN") || row.thickness().equals("MEDIUM")
                || row.overallConfidence() < 0.75d;
    }

    private Comparator<ReviewRow> riskOrder() {
        return Comparator.comparingDouble(ReviewRow::overallConfidence)
                .thenComparing(ReviewRow::categoryCode).thenComparing(ReviewRow::jobId);
    }

    private ReviewRow reviewRow(CleanFashionDatasetAdapter.ResolvedAsset asset) {
        JsonNode item = asset.metadata();
        JsonNode fabric = item.path("fabricProperties");
        return new ReviewRow(asset.jobId(), asset.itemIndex(), code(item.path("categoryCode").asText()),
                code(item.path("subCategoryCode").asText()), item.path("displayName").asText(),
                code(fabric.path("thickness").asText()), code(fabric.path("breathability").asText()),
                textList(item.path("materialCodes")), textList(item.path("seasonCodes")),
                item.path("confidence").path("overall").asDouble(0d), textList(item.path("uncertainFields")),
                asset.cutoutSha256(), asset.cutoutPath().toAbsolutePath().normalize().toString());
    }

    private void writeWorkbook(Path output, List<ReviewRow> rows) throws Exception {
        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            XSSFSheet instructions = workbook.createSheet("填写说明");
            instructions.setColumnWidth(0, 28 * 256);
            instructions.setColumnWidth(1, 100 * 256);
            String[][] notes = {
                    {"目标", "只复核厚薄和透气性客观属性，不评价检索相关性，不直接修改数据库。"},
                    {"厚薄填写", "仅填 LIGHT / MEDIUM / HEAVY / UNKNOWN；看不清或无法可靠判断时填 UNKNOWN。"},
                    {"透气性填写", "仅填 HIGH / MEDIUM / LOW / UNKNOWN；不能仅凭颜色或季节推断。"},
                    {"一致性", "当前值与人工判断一致填 Y，不一致填 N；UNKNOWN 也是合法结论。"},
                    {"备注", "不一致时说明可见依据，例如面料厚重、明显网眼、薄透、内衬、牛仔等。"},
                    {"治理边界", "表格回收后先形成 identity/SHA 保护的 correction overlay，再做 preflight；不会覆盖原始纯净 JSON。"}
            };
            for (int i = 0; i < notes.length; i++) {
                var row = instructions.createRow(i);
                row.createCell(0).setCellValue(notes[i][0]);
                row.createCell(1).setCellValue(notes[i][1]);
            }

            XSSFSheet sheet = workbook.createSheet("面料属性复评");
            String[] headers = {"序号", "真实切图", "jobId", "大类", "子类", "当前名称", "当前厚薄",
                    "当前透气性", "材质标签", "季节标签", "整体置信度", "原不确定字段", "切图SHA-256",
                    "人工厚薄", "人工透气性", "是否与当前一致(Y/N)", "人工备注"};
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
                row.setHeightInPoints(92);
                Object[] values = {i + 1, "", value.jobId(), value.categoryCode(), value.subCategoryCode(),
                        value.displayName(), value.thickness(), value.breathability(), String.join(",", value.materials()),
                        String.join(",", value.seasons()), value.overallConfidence(),
                        String.join(",", value.uncertainFields()), value.cutoutSha256(), "", "", "", ""};
                for (int c = 0; c < values.length; c++) {
                    Cell cell = row.createCell(c);
                    if (values[c] instanceof Number n) cell.setCellValue(n.doubleValue());
                    else cell.setCellValue(String.valueOf(values[c]));
                    cell.setCellStyle(body);
                }
                int picture = workbook.addPicture(Files.readAllBytes(Path.of(value.cutoutPath())),
                        XSSFWorkbook.PICTURE_TYPE_PNG);
                XSSFClientAnchor anchor = new XSSFClientAnchor(5_000, 5_000, -5_000, -5_000,
                        1, i + 1, 2, i + 2);
                anchor.setAnchorType(org.apache.poi.ss.usermodel.ClientAnchor.AnchorType.MOVE_AND_RESIZE);
                drawing.createPicture(anchor, picture);
            }
            int[] widths = {7, 18, 20, 12, 18, 28, 13, 15, 24, 22, 13, 28, 66, 14, 15, 20, 42};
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
        style.setBorderBottom(BorderStyle.THIN);
        return style;
    }

    private static List<String> textList(JsonNode node) {
        List<String> result = new ArrayList<>();
        if (node.isArray()) node.forEach(value -> result.add(value.asText()));
        return result;
    }

    private static String code(String value) {
        return value == null ? "" : value.strip().toUpperCase().replace(' ', '_').replace('-', '_');
    }

    private record ReviewRow(String jobId, int itemIndex, String categoryCode, String subCategoryCode,
            String displayName, String thickness, String breathability, List<String> materials,
            List<String> seasons, double overallConfidence, List<String> uncertainFields,
            String cutoutSha256, String cutoutPath) { }
}
