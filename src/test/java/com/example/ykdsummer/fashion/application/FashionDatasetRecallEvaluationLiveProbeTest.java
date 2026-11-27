package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.domain.FashionQueryIntentResolver;
import com.example.ykdsummer.fashion.domain.FashionResolvedSearch;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Opt-in evaluation of the real clean dataset retrieval path. This is a smoke evaluation,
 * not a human-labelled benchmark: it reports non-empty, category precision and attribute hit@K.
 */
@EnabledIfEnvironmentVariable(named = "FASHION_RECALL_EVAL", matches = "true")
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
class FashionDatasetRecallEvaluationLiveProbeTest {
    /** These exact queries are intentionally allowed to return zero: the clean library has no knit vest. */
    private static final Set<String> KNOWN_EMPTY_EXACT_QUERIES = Set.of(
            "米色针织上衣", "白色针织背心", "黑色针织背心");
    private static final Set<String> TOP_CODES = Set.of(
            "TOP", "T_SHIRT", "SHIRT", "KNITWEAR", "POLO", "POLO_SHIRT", "KNIT_TOP",
            "CARDIGAN", "HOODIE", "SWEATSHIRT", "VEST", "OVERSHIRT");
    private static final Set<String> BOTTOM_CODES = Set.of(
            "BOTTOM", "JEANS", "STRAIGHT_PANTS", "SKIRT", "CASUAL_PANTS", "CARGO_PANTS",
            "TROUSERS", "SWEATPANTS", "SHORTS", "DENIM_SHORTS");
    private static final List<Case> CASES = List.of(
            new Case("白色休闲T恤", "TOP", List.of("白", "T恤")),
            new Case("黑色休闲T恤", "TOP", List.of("黑", "T恤")),
            new Case("灰色休闲T恤", "TOP", List.of("灰", "T恤")),
            new Case("蓝色休闲T恤", "TOP", List.of("蓝", "T恤")),
            new Case("白色短袖上衣", "TOP", List.of("白", "上衣")),
            new Case("黑色短袖上衣", "TOP", List.of("黑", "上衣")),
            new Case("灰色短袖上衣", "TOP", List.of("灰", "上衣")),
            new Case("浅蓝格纹衬衫", "TOP", List.of("浅蓝", "格纹")),
            new Case("深色格纹衬衫", "TOP", List.of("格纹", "衬衫")),
            new Case("格纹衬衫", "TOP", List.of("格纹", "衬衫")),
            new Case("白色衬衫", "TOP", List.of("白", "衬衫")),
            new Case("蓝色衬衫", "TOP", List.of("蓝", "衬衫")),
            new Case("黑色衬衫", "TOP", List.of("黑", "衬衫")),
            new Case("米白色针织上衣", "TOP", List.of("米白", "针织")),
            new Case("米色针织上衣", "TOP", List.of("米色", "针织")),
            new Case("白色针织背心", "TOP", List.of("白", "背心")),
            new Case("黑色针织背心", "TOP", List.of("黑", "背心")),
            new Case("针织上衣", "TOP", List.of("针织", "上衣")),
            new Case("休闲上衣", "TOP", List.of("休闲", "上衣")),
            new Case("夏季上衣", "TOP", List.of("夏季", "上衣")),
            new Case("宽松上衣", "TOP", List.of("宽松", "上衣")),
            new Case("宽松T恤", "TOP", List.of("宽松", "T恤")),
            new Case("印花T恤", "TOP", List.of("印花", "T恤")),
            new Case("条纹上衣", "TOP", List.of("条纹", "上衣")),
            new Case("灰色针织Polo", "TOP", List.of("灰", "针织")),
            new Case("白色图案T恤", "TOP", List.of("白", "图案")),
            new Case("黑色短袖", "TOP", List.of("黑", "短袖")),
            new Case("浅色上衣", "TOP", List.of("浅", "上衣")),
            new Case("休闲短袖", "TOP", List.of("休闲", "短袖")),
            new Case("夏季短袖上衣", "TOP", List.of("夏季", "上衣")),
            new Case("夏季休闲宽松裤子", "BOTTOM", List.of("裤", "休闲")),
            new Case("蓝色牛仔裤", "BOTTOM", List.of("蓝", "牛仔")),
            new Case("黑色宽松裤", "BOTTOM", List.of("黑", "裤")),
            new Case("深灰宽松裤", "BOTTOM", List.of("深灰", "裤")),
            new Case("黑色超宽松休闲裤", "BOTTOM", List.of("黑", "宽松")),
            new Case("蓝色阔腿裤", "BOTTOM", List.of("蓝", "阔腿")),
            new Case("浅蓝阔腿裤", "BOTTOM", List.of("浅蓝", "阔腿")),
            new Case("深灰阔腿裤", "BOTTOM", List.of("深灰", "阔腿")),
            new Case("黑色阔腿裤", "BOTTOM", List.of("黑", "阔腿")),
            new Case("直筒裤", "BOTTOM", List.of("直筒", "裤")),
            new Case("宽松直筒裤", "BOTTOM", List.of("宽松", "直筒")),
            new Case("牛仔裤", "BOTTOM", List.of("牛仔", "裤")),
            new Case("休闲裤", "BOTTOM", List.of("休闲", "裤")),
            new Case("长裤", "BOTTOM", List.of("长裤", "裤")),
            new Case("短裤", "BOTTOM", List.of("短裤", "下装")),
            new Case("黑色短裤", "BOTTOM", List.of("黑", "短裤")),
            new Case("深灰短裤", "BOTTOM", List.of("深灰", "短裤")),
            new Case("棕灰短裤", "BOTTOM", List.of("棕灰", "短裤")),
            new Case("白色裤子", "BOTTOM", List.of("白", "裤")),
            new Case("米色裤子", "BOTTOM", List.of("米", "裤")),
            new Case("灰色裤子", "BOTTOM", List.of("灰", "裤")),
            new Case("男士裤子", "BOTTOM", List.of("裤")),
            new Case("夏季裤子", "BOTTOM", List.of("夏季", "裤")),
            new Case("休闲下装", "BOTTOM", List.of("休闲", "下装")),
            new Case("宽松下装", "BOTTOM", List.of("宽松", "下装")),
            new Case("深色下装", "BOTTOM", List.of("深色", "下装")),
            new Case("裤子", "BOTTOM", List.of("裤")),
            new Case("牛仔阔腿裤", "BOTTOM", List.of("牛仔", "阔腿")),
            new Case("黑色休闲裤", "BOTTOM", List.of("黑", "休闲裤")),
            new Case("蓝色休闲裤", "BOTTOM", List.of("蓝", "休闲裤"))
    );

    @Autowired private FashionDatasetCandidateService candidates;
    @Autowired private FashionReferenceService references;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void reportsRetrievalQualityAcrossRepresentativeQueries() throws Exception {
        List<Case> cases = selectedCases();
        int nonEmpty = 0;
        int categoryHits = 0;
        int attributeHits = 0;
        int imageHits = 0;
        int returned = 0;
        List<LinkedHashMap<String, Object>> exportedRows = new ArrayList<>();
        List<LinkedHashMap<String, Object>> exportedDiagnostics = new ArrayList<>();
        Path exportRoot = exportRoot();
        Path exportImages = exportRoot == null ? null : exportRoot.resolve("images");
        if (exportImages != null) Files.createDirectories(exportImages);
        for (int caseOffset = 0; caseOffset < cases.size(); caseOffset++) {
            Case testCase = cases.get(caseOffset);
            FashionProductSearch request = new FashionProductSearch(
                    testCase.query(), testCase.category(), null, null, null, null, null, null, 5);
            FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(request);
            FashionDatasetSearchResult search = candidates.searchWithDiagnostics(request);
            List<FashionExternalCandidate> result = search.candidates();
            int structuredMatches = references.search(resolved.criteria(), 2000).stream()
                    .flatMap(look -> look.garments().stream())
                    .filter(resolved::matches)
                    .toList().size();
            boolean hasResult = !result.isEmpty();
            boolean categoryHit = hasResult && result.stream().allMatch(value -> inRequestedCategory(value, testCase.category()));
            boolean attributeHit = hasResult && result.stream().anyMatch(value -> containsExpected(value, testCase.terms()));
            boolean imageHit = hasResult && result.stream().allMatch(value -> candidates.image(value).isPresent());
            if (hasResult) nonEmpty++;
            if (categoryHit) categoryHits++;
            if (attributeHit) attributeHits++;
            if (imageHit) imageHits++;
            returned += result.size();
            if (exportRoot != null) {
                int caseNo = Integer.parseInt(System.getProperty("fashion.recall.start", "0")) + caseOffset + 1;
                LinkedHashMap<String, Object> diagnostic = new LinkedHashMap<>();
                diagnostic.put("caseNo", caseNo);
                diagnostic.put("query", testCase.query());
                diagnostic.put("criteriaSummary", search.criteriaSummary());
                diagnostic.put("semanticHits", search.semanticHits());
                diagnostic.put("structuredMatches", structuredMatches);
                diagnostic.put("structuredMissGap", Math.max(0, structuredMatches - search.semanticHardMatched()));
                diagnostic.put("structuredPoolHits", search.structuredPoolHits());
                diagnostic.put("semanticHardMatched", search.semanticHardMatched());
                diagnostic.put("hardMatched", search.hardMatched());
                diagnostic.put("criteriaRejected", search.criteriaRejected());
                diagnostic.put("categoryRejected", search.categoryRejected());
                diagnostic.put("returned", result.size());
                diagnostic.put("usedStructuredPool", search.usedStructuredPool());
                exportedDiagnostics.add(diagnostic);
                for (int rank = 0; rank < result.size(); rank++) {
                    FashionExternalCandidate candidate = result.get(rank);
                    String fileName = String.format(Locale.ROOT, "%02d_%d_%s.png", caseNo, rank + 1,
                            candidate.candidateCode().replaceAll("[^A-Za-z0-9_-]", "_"));
                    Files.write(exportImages.resolve(fileName), candidates.image(candidate).orElseThrow());
                    LinkedHashMap<String, Object> row = new LinkedHashMap<>();
                    row.put("caseNo", caseNo);
                    row.put("query", testCase.query());
                    row.put("expectedCategory", testCase.category());
                    row.put("rank", rank + 1);
                    row.put("candidateCode", candidate.candidateCode());
                    row.put("displayName", candidate.displayName());
                    row.put("categoryCode", candidate.categoryCode());
                    row.put("subCategoryCode", candidate.subCategoryCode());
                    row.put("color", candidate.colorPrimary());
                    row.put("styleTags", candidate.styleTags());
                    row.put("sourceLookCode", candidate.sourceLookCode());
                    row.put("sourceLookId", candidate.sourceLookId());
                    row.put("sourceItemIndex", candidate.sourceItemIndex());
                    row.put("retrievalChannel", candidate.retrievalChannel());
                    row.put("hasSemanticScore", candidate.hasSemanticScore());
                    row.put("relevanceScore", candidate.relevanceScore());
                    row.put("fitCode", candidate.fitCode());
                    row.put("patternCode", candidate.patternCode());
                    row.put("imageSha256", candidate.imageSha256());
                    row.put("imageFile", "images/" + fileName);
                    exportedRows.add(row);
                }
            }
            System.err.printf(Locale.ROOT,
                    "[fashion-recall] query=%s returned=%d structuredMatches=%d semanticHardMatched=%d categoryPrecision=%s attributeHitAt5=%s imageHitAt5=%s categories=%s top=%s%n",
                    testCase.query(), result.size(), structuredMatches, search.semanticHardMatched(),
                    categoryHit, attributeHit, imageHit,
                    result.stream().map(FashionExternalCandidate::categoryCode).toList(),
                    result.isEmpty() ? "-" : result.getFirst().displayName());
        }
        System.err.printf(Locale.ROOT,
                "[fashion-recall-summary] queries=%d nonEmptyRate=%.3f categoryPerfectRate=%.3f attributeHitRate=%.3f imageHitRate=%.3f averageReturned=%.2f%n",
                cases.size(), ratio(nonEmpty, cases.size()), ratio(categoryHits, cases.size()),
                ratio(attributeHits, cases.size()), ratio(imageHits, cases.size()), returned / (double) cases.size());
        if (exportRoot != null) {
            Files.createDirectories(exportRoot);
            int start = integer(System.getProperty("fashion.recall.start"), 0);
            int count = integer(System.getProperty("fashion.recall.count"), cases.size());
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(
                    exportRoot.resolve("candidates-" + start + "-" + count + ".json").toFile(), exportedRows);
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(
                    exportRoot.resolve("retrieval-diagnostics-" + start + "-" + count + ".json").toFile(),
                    exportedDiagnostics);
        }
        int evaluableCases = (int) cases.stream()
                .filter(testCase -> !KNOWN_EMPTY_EXACT_QUERIES.contains(testCase.query())).count();
        int minimumExpected = (int) Math.ceil(evaluableCases * 0.9d);
        assertThat(nonEmpty).as("queries should return candidates").isGreaterThanOrEqualTo(minimumExpected);
        assertThat(categoryHits).as("returned candidates should stay in the requested category")
                .isGreaterThanOrEqualTo(minimumExpected);
        assertThat(attributeHits).as("queries should hit at least one expected attribute")
                .isGreaterThanOrEqualTo((int) Math.ceil(evaluableCases * 0.8d));
        assertThat(imageHits).as("returned candidates should have images")
                .isGreaterThanOrEqualTo(minimumExpected);
    }

    private static boolean containsExpected(FashionExternalCandidate candidate, List<String> terms) {
        String text = String.join(" ", List.of(candidate.displayName(), candidate.colorPrimary(),
                String.join(" ", candidate.styleTags()), candidate.categoryCode(), candidate.subCategoryCode())).toLowerCase(Locale.ROOT);
        return terms.stream().flatMap(value -> aliases(value).stream())
                .map(value -> value.toLowerCase(Locale.ROOT)).anyMatch(text::contains);
    }

    private static List<String> aliases(String value) {
        return switch (value) {
            case "休闲" -> List.of("休闲", "casual");
            case "夏季" -> List.of("夏季", "summer");
            case "宽松" -> List.of("宽松", "relaxed", "oversized");
            case "针织" -> List.of("针织", "knit", "knitwear");
            case "印花" -> List.of("印花", "print", "graphic");
            case "条纹" -> List.of("条纹", "stripe");
            case "格纹" -> List.of("格纹", "plaid", "check");
            case "深色" -> List.of("深色", "dark", "black", "navy");
            case "下装" -> List.of("下装", "bottom");
            default -> List.of(value);
        };
    }

    private static boolean inRequestedCategory(FashionExternalCandidate candidate, String category) {
        String actual = candidate.categoryCode() == null ? "" : candidate.categoryCode().toUpperCase(Locale.ROOT);
        return switch (category.toUpperCase(Locale.ROOT)) {
            case "TOP" -> TOP_CODES.contains(actual);
            case "BOTTOM" -> BOTTOM_CODES.contains(actual);
            default -> category.equalsIgnoreCase(actual);
        };
    }

    private static double ratio(int numerator, int denominator) {
        return denominator == 0 ? 0d : numerator / (double) denominator;
    }

    private static List<Case> selectedCases() {
        int start = integer(System.getProperty("fashion.recall.start"), 0);
        int count = integer(System.getProperty("fashion.recall.count"), CASES.size());
        if (start < 0 || start >= CASES.size() || count < 1) {
            throw new IllegalArgumentException("fashion recall batch is outside the 60-case evaluation set");
        }
        return CASES.subList(start, Math.min(CASES.size(), start + count));
    }

    private static int integer(String value, int fallback) {
        try { return value == null || value.isBlank() ? fallback : Integer.parseInt(value); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    private static Path exportRoot() {
        String value = System.getProperty("fashion.recall.exportRoot", "").strip();
        return value.isBlank() ? null : Path.of(value).toAbsolutePath();
    }

    private record Case(String query, String category, List<String> terms) { }
}
