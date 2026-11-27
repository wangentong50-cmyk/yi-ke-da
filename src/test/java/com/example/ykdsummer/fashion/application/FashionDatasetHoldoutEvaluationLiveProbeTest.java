package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.domain.FashionQueryIntentResolver;
import com.example.ykdsummer.fashion.domain.FashionReferenceGarment;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import com.example.ykdsummer.fashion.domain.FashionResolvedSearch;
import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import com.example.ykdsummer.fashion.domain.SemanticReferenceGarmentMatch;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Read-only holdout export. It deliberately does not assert manual relevance;
 * it freezes multi-route candidate pools for the next blind review.
 */
@EnabledIfEnvironmentVariable(named = "FASHION_RECALL_HOLDOUT", matches = "true")
@SpringBootTest(
        properties = {
                "ilink.enabled=false",
                "app.persistence.enabled=true",
                "app.persistence.redis.enabled=false",
                "app.admin.enabled=false",
                "app.fashion.semantic.enabled=true",
                "app.fashion.reference.enabled=true",
                "app.fashion.reference.import-enabled=false"
        },
        webEnvironment = SpringBootTest.WebEnvironment.NONE
)
class FashionDatasetHoldoutEvaluationLiveProbeTest {
    private static final List<HoldoutCase> CASES = List.of(
            c("白色Polo衫", "TOP", "精确子类+颜色", List.of("白", "Polo")),
            c("黑色Polo上衣", "TOP", "精确子类+颜色", List.of("黑", "Polo")),
            c("蓝色Polo上衣", "TOP", "精确子类+颜色", List.of("蓝", "Polo")),
            c("灰色衬衫", "TOP", "精确子类+颜色", List.of("灰", "衬衫")),
            c("米白色衬衫", "TOP", "精确子类+颜色", List.of("米白", "衬衫")),
            c("卡其色衬衫", "TOP", "精确子类+颜色", List.of("卡其", "衬衫")),
            c("黑色针织上衣", "TOP", "精确子类+颜色", List.of("黑", "针织")),
            c("灰色针织上衣", "TOP", "精确子类+颜色", List.of("灰", "针织")),
            c("白色卫衣", "TOP", "精确子类+颜色", List.of("白", "卫衣")),
            c("黑色连帽卫衣", "TOP", "精确子类+颜色", List.of("黑", "卫衣")),
            c("灰色背心", "TOP", "精确子类+颜色", List.of("灰", "背心")),
            c("白色背心", "TOP", "精确子类+颜色", List.of("白", "背心")),
            c("白色夹克", "OUTERWEAR", "外套+颜色", List.of("白", "夹克")),
            c("黑色夹克", "OUTERWEAR", "外套+颜色", List.of("黑", "夹克")),
            c("蓝色夹克", "OUTERWEAR", "外套+颜色", List.of("蓝", "夹克")),
            c("黑色西裤", "BOTTOM", "精确子类+颜色", List.of("黑", "西裤")),
            c("灰色直筒裤", "BOTTOM", "版型+颜色", List.of("灰", "直筒")),
            c("白色牛仔裤", "BOTTOM", "材质+颜色", List.of("白", "牛仔")),
            c("卡其休闲裤", "BOTTOM", "精确子类+颜色", List.of("卡其", "休闲裤")),
            c("蓝色短裤", "BOTTOM", "精确子类+颜色", List.of("蓝", "短裤")),
            c("白色短裤", "BOTTOM", "精确子类+颜色", List.of("白", "短裤")),
            c("格纹短裤", "BOTTOM", "图案+子类", List.of("格纹", "短裤")),
            c("条纹衬衫", "TOP", "图案+子类", List.of("条纹", "衬衫")),
            c("纯色衬衫", "TOP", "图案+子类", List.of("纯色", "衬衫")),
            c("印花上衣", "TOP", "图案+大类", List.of("印花", "上衣")),
            c("修身裤", "BOTTOM", "版型", List.of("修身", "裤")),
            c("窄脚裤", "BOTTOM", "版型", List.of("窄脚", "裤")),
            c("宽松短袖上衣", "TOP", "版型+大类", List.of("宽松", "短袖")),
            c("超宽松休闲裤", "BOTTOM", "版型+子类", List.of("宽松", "休闲裤")),
            c("不要牛仔裤的蓝色裤子", "BOTTOM", "否定条件", List.of("蓝", "裤")),
            c("不要短裤的休闲裤", "BOTTOM", "否定条件", List.of("休闲裤")),
            c("不要Polo的黑色短袖上衣", "TOP", "否定条件", List.of("黑", "短袖")),
            c("不要夹克的黑色上衣", "TOP", "否定条件", List.of("黑", "上衣")),
            c("不想要牛仔的长裤", "BOTTOM", "否定条件", List.of("长裤")),
            c("男士上衣", "TOP", "宽泛类别", List.of("上衣")),
            c("男士下装", "BOTTOM", "宽泛类别", List.of("下装")),
            c("夏季休闲上衣", "TOP", "宽泛类别", List.of("夏季", "上衣")),
            c("日常下装", "BOTTOM", "宽泛类别", List.of("下装")),
            c("宽松裤子", "BOTTOM", "宽泛类别", List.of("宽松", "裤")),
            c("深色休闲上衣", "TOP", "色调+风格", List.of("深色", "休闲"))
    );

    @Autowired private FashionDatasetCandidateService candidates;
    @Autowired private FashionReferenceService references;
    @Autowired private FashionReferenceSemanticSearchService semantic;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void exportsUntunedMultiRouteHoldout() throws Exception {
        List<HoldoutCase> selectedCases = selectedCases();
        boolean exportImages = Boolean.parseBoolean(System.getProperty("fashion.holdout.exportImages", "true"));
        int holdoutStart = integer(System.getProperty("fashion.holdout.start"), 0);
        Path root = exportRoot();
        Files.createDirectories(root);
        if (exportImages) Files.createDirectories(root.resolve("images"));
        List<Map<String, Object>> cases = new ArrayList<>();
        List<Map<String, Object>> finalRows = new ArrayList<>();
        int imageCount = 0;
        for (int index = 0; index < selectedCases.size(); index++) {
            HoldoutCase testCase = selectedCases.get(index);
            int holdoutNo = holdoutStart + index + 1;
            FashionProductSearch request = new FashionProductSearch(
                    testCase.query(), testCase.category(), null, null, null, null, null, null, 5);
            FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(request,
                    FashionSearchScope.PUBLIC_REFERENCE);
            FashionDatasetSearchResult finalSearch = candidates.searchWithDiagnostics(request);
            String query = query(request, resolved);
            FashionReferenceSemanticSearchService.GarmentSearchResult semanticEvidence =
                    semantic.searchGarmentsWithDiagnostics(query, resolved.criteria(), 20);
            List<SemanticReferenceGarmentMatch> semanticRawRows = semanticEvidence.rawMatches();
            List<SemanticReferenceGarmentMatch> semanticRows = semanticEvidence.hardMatches();
            List<SemanticReferenceGarmentMatch> structuredRows = references.searchHard(resolved.criteria(), 2000).stream()
                    .flatMap(look -> look.garments().stream()
                            .filter(resolved::matches)
                            .map(garment -> new SemanticReferenceGarmentMatch(look, garment, -1d)))
                    .limit(20)
                    .toList();
            List<Map<String, Object>> pool = mergePool(semanticRows, structuredRows);
            LinkedHashMap<String, Object> summary = new LinkedHashMap<>();
            summary.put("holdoutNo", holdoutNo);
            summary.put("query", testCase.query());
            summary.put("group", testCase.group());
            summary.put("expectedCategory", testCase.category());
            summary.put("expectedTerms", testCase.terms());
            summary.put("criteriaSummary", resolved.criteria().summary());
            summary.put("sourceScope", resolved.sourceScope().code());
            summary.put("hardConstraints", resolved.hardConstraints());
            summary.put("relaxableConstraints", resolved.relaxableConstraints());
            summary.put("semanticRawTop20", semanticRawRows.size());
            summary.put("semanticTop20", semanticRows.size());
            summary.put("semanticRejectedByFinalGate", semanticRawRows.size() - semanticRows.size());
            summary.put("structuredTop20", structuredRows.size());
            summary.put("candidatePoolSize", pool.size());
            summary.put("finalReturned", finalSearch.candidates().size());
            summary.put("finalSearchDiagnostics", Map.of(
                    "semanticHits", finalSearch.semanticHits(),
                    "semanticHardMatched", finalSearch.semanticHardMatched(),
                    "structuredPoolHits", finalSearch.structuredPoolHits(),
                    "hardMatched", finalSearch.hardMatched(),
                    "criteriaRejected", finalSearch.criteriaRejected(),
                    "categoryRejected", finalSearch.categoryRejected(),
                    "usedStructuredPool", finalSearch.usedStructuredPool(),
                    "semanticAvailable", finalSearch.semanticAvailable()));
            summary.put("retrievalEvidence", finalSearch.retrievalEvidence());
            summary.put("candidatePool", pool);
            cases.add(summary);
            for (int rank = 0; rank < finalSearch.candidates().size(); rank++) {
                FashionExternalCandidate candidate = finalSearch.candidates().get(rank);
                String fileName = String.format(Locale.ROOT, "case_%02d_rank_%d.png", holdoutNo, rank + 1);
                if (exportImages) {
                    Files.write(root.resolve("images").resolve(fileName), candidates.image(candidate).orElseThrow());
                    imageCount++;
                }
                LinkedHashMap<String, Object> row = new LinkedHashMap<>();
                row.put("holdoutNo", holdoutNo);
                row.put("query", testCase.query());
                row.put("group", testCase.group());
                row.put("expectedCategory", testCase.category());
                row.put("rank", rank + 1);
                row.put("candidateCode", candidate.candidateCode());
                row.put("displayName", candidate.displayName());
                row.put("categoryCode", candidate.categoryCode());
                row.put("subCategoryCode", candidate.subCategoryCode());
                row.put("color", candidate.colorPrimary());
                row.put("fitCode", candidate.fitCode());
                row.put("patternCode", candidate.patternCode());
                row.put("retrievalChannel", candidate.retrievalChannel());
                row.put("relevanceScore", candidate.relevanceScore());
                row.put("imageSha256", candidate.imageSha256());
                row.put("imageFile", exportImages ? "images/" + fileName : "");
                finalRows.add(row);
            }
        }
        String batchName = System.getProperty("fashion.holdout.batchName", "0-40");
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(root.resolve("holdout-pool-" + batchName + ".json").toFile(), cases);
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(root.resolve("final-candidates-" + batchName + ".json").toFile(), finalRows);
        LinkedHashMap<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("version", System.getProperty("fashion.holdout.version", "holdout-v1"));
        manifest.put("queryCount", selectedCases.size());
        manifest.put("candidateRows", finalRows.size());
        manifest.put("imageCount", imageCount);
        manifest.put("groups", selectedCases.stream().map(HoldoutCase::group).distinct().toList());
        manifest.put("manualLabels", "PENDING");
        manifest.put("scope", "PUBLIC_REFERENCE / clean dataset; read-only export");
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(root.resolve("manifest.json").toFile(), manifest);
        assertThat(cases).hasSize(selectedCases.size());
        boolean requireMinimumCandidates = Boolean.parseBoolean(
                System.getProperty("fashion.holdout.requireMinimumCandidates", "true"));
        if (requireMinimumCandidates) {
            assertThat(finalRows.size()).isGreaterThanOrEqualTo(Math.min(100, selectedCases.size() * 2));
        }
    }

    private static List<Map<String, Object>> mergePool(
            List<SemanticReferenceGarmentMatch> semanticRows,
            List<SemanticReferenceGarmentMatch> structuredRows) {
        Map<String, Map<String, Object>> merged = new LinkedHashMap<>();
        semanticRows.forEach(row -> put(merged, row, "SEMANTIC_VECTOR"));
        structuredRows.forEach(row -> put(merged, row, "STRUCTURED_ATTRIBUTE"));
        return List.copyOf(merged.values());
    }

    private static void put(Map<String, Map<String, Object>> merged,
            SemanticReferenceGarmentMatch row, String channel) {
        if (row == null || row.look() == null || row.garment() == null) return;
        FashionReferenceGarment garment = row.garment();
        String key = row.look().id() + "-" + garment.itemIndex();
        merged.putIfAbsent(key, garment(row.look(), garment, row.score(), channel));
    }

    private static Map<String, Object> garment(FashionReferenceLook look,
            FashionReferenceGarment garment, double score, String channel) {
        LinkedHashMap<String, Object> row = new LinkedHashMap<>();
        row.put("candidateCode", "DATASET-" + look.referenceCode() + "-" + garment.itemIndex());
        row.put("displayName", garment.displayName());
        row.put("categoryCode", garment.categoryCode());
        row.put("subCategoryCode", garment.subCategoryCode());
        row.put("color", garment.colorPrimary());
        row.put("fitCode", garment.fitCode());
        row.put("patternCode", garment.patternCode());
        row.put("sourceLookCode", look.referenceCode());
        row.put("sourceLookId", look.id());
        row.put("sourceItemIndex", garment.itemIndex());
        row.put("retrievalChannel", channel);
        row.put("relevanceScore", score);
        row.put("imageAssetId", garment.cutoutAssetId());
        row.put("imageAssetVersion", garment.cutoutAssetVersion());
        row.put("imageSha256", garment.cutoutSha256());
        return row;
    }

    private static String query(FashionProductSearch request, FashionResolvedSearch resolved) {
        List<String> parts = new ArrayList<>();
        add(parts, request.keyword());
        add(parts, request.categoryCode());
        add(parts, resolved.criteria().patternCode());
        add(parts, resolved.criteria().silhouetteCode());
        add(parts, resolved.criteria().lengthCode());
        add(parts, resolved.criteria().material());
        return String.join("，", parts);
    }

    private static void add(List<String> parts, String value) {
        if (value != null && !value.isBlank()) parts.add(value.strip());
    }

    private static Path exportRoot() {
        String value = System.getProperty("fashion.holdout.exportRoot", "").strip();
        return value.isBlank()
                ? Path.of("outputs/fashion-recall-evaluation-20260804-holdout-v1").toAbsolutePath()
                : Path.of(value).toAbsolutePath();
    }

    private static List<HoldoutCase> selectedCases() {
        String queryFile = System.getProperty("fashion.holdout.queryFile", "").strip();
        List<HoldoutCase> sourceCases = queryFile.isBlank() ? CASES : loadCases(Path.of(queryFile));
        int start = integer(System.getProperty("fashion.holdout.start"), 0);
        int count = integer(System.getProperty("fashion.holdout.count"), sourceCases.size());
        if (start < 0 || start >= sourceCases.size() || count < 1) {
            throw new IllegalArgumentException("fashion holdout batch is outside the configured evaluation set");
        }
        return sourceCases.subList(start, Math.min(sourceCases.size(), start + count));
    }

    private static List<HoldoutCase> loadCases(Path file) {
        try {
            var root = new ObjectMapper().readTree(file.toFile());
            if (!root.isArray()) throw new IllegalArgumentException("holdout query file must be an array");
            List<HoldoutCase> result = new ArrayList<>();
            root.forEach(node -> result.add(c(node.path("query").asText(), node.path("category").asText(),
                    node.path("group").asText(), strings(node.path("terms")))));
            if (result.isEmpty()) throw new IllegalArgumentException("holdout query file is empty");
            return List.copyOf(result);
        } catch (Exception failure) {
            throw new IllegalArgumentException("cannot read holdout query file: " + file, failure);
        }
    }

    private static List<String> strings(com.fasterxml.jackson.databind.JsonNode node) {
        if (node == null || !node.isArray()) return List.of();
        List<String> result = new ArrayList<>();
        node.forEach(value -> { if (value.isTextual() && !value.asText().isBlank()) result.add(value.asText()); });
        return List.copyOf(result);
    }

    private static int integer(String value, int fallback) {
        try { return value == null || value.isBlank() ? fallback : Integer.parseInt(value); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    private static HoldoutCase c(String query, String category, String group, List<String> terms) {
        return new HoldoutCase(query, category, group, terms);
    }

    private record HoldoutCase(String query, String category, String group, List<String> terms) { }
}
