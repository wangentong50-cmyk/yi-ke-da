package com.example.ykdsummer.fashion.application;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.domain.FashionQueryIntentResolver;
import com.example.ykdsummer.fashion.domain.FashionResolvedSearch;
import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import com.example.ykdsummer.fashion.domain.SemanticReferenceGarmentMatch;
import com.example.ykdsummer.fashion.config.FashionSemanticConfiguration;
import com.example.ykdsummer.fashion.config.FashionSemanticProperties;
import com.example.ykdsummer.fashion.persistence.JdbcFashionReferenceRepository;
import com.example.ykdsummer.persistence.PersistenceProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Opt-in, read-only paired comparison. Real vector hits are frozen once per case;
 * both variants then use the same Java hard gates and business reranker. SQL fallback,
 * expert review and visual anchor identification are intentionally out of scope.
 */
@EnabledIfEnvironmentVariable(named = "FASHION_DUAL_RECALL_EVAL", matches = "true")
@SpringBootTest(classes = FashionDualRecallComparisonLiveProbeTest.ReadOnlyConfiguration.class, properties = {
        "ilink.enabled=false", "app.persistence.enabled=true", "app.persistence.redis.enabled=false",
        "app.admin.enabled=false", "app.fashion.semantic.enabled=true",
        "app.fashion.reference.enabled=true", "app.fashion.reference.import-enabled=false"
}, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class FashionDualRecallComparisonLiveProbeTest {
    private static final int FINAL_LIMIT = 6;
    private static final int ADMISSION_LIMIT = 30; // production retrievalLimit(6)
    private static final List<Case> CASES = List.of(
            new Case("gray-trousers-commute", "TOP", "保留灰色宽松长裤，通勤场景，寻找可搭配的上衣",
                    "保留灰色宽松长裤，通勤场景，寻找可搭配的上衣；穿搭参考方向：比较藏蓝色、黑色、蓝色或棕色上衣的不同搭配方向；比较常规轮廓或衣长较利落的上衣搭配方向"),
            new Case("black-trousers-daily", "TOP", "保留黑色长裤，日常场景，寻找可搭配的上衣",
                    "保留黑色长裤，日常场景，寻找可搭配的上衣；穿搭参考方向：比较蓝色、灰色、白色或棕色上衣的不同搭配方向"),
            new Case("khaki-trousers-commute", "TOP", "保留卡其色长裤，通勤场景，寻找可搭配的上衣",
                    "保留卡其色长裤，通勤场景，寻找可搭配的上衣；穿搭参考方向：比较藏蓝色、灰色或橄榄绿上衣的不同搭配方向"),
            new Case("navy-top-commute", "BOTTOM", "保留藏蓝色上衣，通勤场景，寻找可搭配的下装",
                    "保留藏蓝色上衣，通勤场景，寻找可搭配的下装；穿搭参考方向：比较灰色、米色或棕色下装的不同搭配方向"),
            new Case("white-top-daily", "BOTTOM", "保留白色上衣，日常场景，寻找可搭配的下装",
                    "保留白色上衣，日常场景，寻找可搭配的下装；穿搭参考方向：比较藏蓝色、灰色或棕色下装的不同搭配方向"),
            new Case("loose-gray-top-commute", "BOTTOM", "保留灰色宽松上衣，通勤场景，寻找可搭配的下装",
                    "保留灰色宽松上衣，通勤场景，寻找可搭配的下装；穿搭参考方向：比较藏蓝色、黑色、棕色或米色下装的不同搭配方向；比较直筒或常规轮廓下装的搭配方向")
    );

    @Autowired private FashionReferenceSemanticSearchService semantic;
    @Autowired private ObjectMapper json;
    @Autowired private FashionSemanticProperties settings;

    // Load only the real retrieval dependencies: no application workers, cleanup or migrations.
    // Explicit lite configuration; no component stereotype for other tests to scan.
    @EnableConfigurationProperties({FashionSemanticProperties.class, PersistenceProperties.class})
    @Import({FashionSemanticConfiguration.class, JdbcFashionReferenceRepository.class,
            FashionReferenceSemanticSearchService.class})
    static class ReadOnlyConfiguration {
        @Bean ObjectMapper objectMapper() { return new ObjectMapper().findAndRegisterModules(); }
        @Bean(destroyMethod = "close") HikariDataSource dataSource(PersistenceProperties properties) {
            var config = new HikariConfig();
            config.setJdbcUrl(properties.getJdbcUrl());
            config.setUsername(properties.getUsername());
            config.setPassword(properties.getPassword());
            config.setMaximumPoolSize(2);
            config.setReadOnly(true);
            return new HikariDataSource(config);
        }
        @Bean JdbcTemplate jdbcTemplate(HikariDataSource dataSource) { return new JdbcTemplate(dataSource); }
        @Bean TransactionTemplate transactionTemplate(HikariDataSource dataSource) {
            var template = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
            template.setReadOnly(true);
            return template;
        }
    }

    @Test
    void comparesFrozenVectorLanesWithoutChangingProductionFusion() throws Exception {
        Path output = Path.of(System.getProperty("fashion.dualRecall.exportRoot",
                "target/dual-recall-comparison")).toAbsolutePath();
        Files.createDirectories(output);
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<Long, FashionReferenceLook> catalog = new LinkedHashMap<>();
        var manifests = new FashionReferenceVectorDocumentFactory();
        for (Case testCase : CASES) {
            var request = new FashionProductSearch(null, testCase.targetCategory(), null, null,
                    null, null, null, null, FINAL_LIMIT);
            FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(request,
                    FashionSearchScope.EXTERNAL_CANDIDATE);
            long started = System.nanoTime();
            var original = semantic.searchQualifiedGarments(testCase.originalQuery(),
                    resolved.criteria(), ADMISSION_LIMIT);
            long originalMs = elapsedMs(started);
            started = System.nanoTime();
            var knowledge = semantic.searchQualifiedGarments(testCase.knowledgeQuery(),
                    resolved.criteria(), ADMISSION_LIMIT);
            long knowledgeMs = elapsedMs(started);
            assertTrue(original != null && original.semanticAvailable(),
                    "Original Qdrant lane unavailable for " + testCase.id());
            assertTrue(knowledge != null && knowledge.semanticAvailable(),
                    "Knowledge Qdrant lane unavailable for " + testCase.id());
            assertTrue(!original.rawMatches().isEmpty() && !knowledge.rawMatches().isEmpty(),
                    "Both real vector lanes must have version-valid hits for " + testCase.id());
            for (var match : java.util.stream.Stream.concat(original.rawMatches().stream(),
                    knowledge.rawMatches().stream()).toList()) {
                var prior = catalog.putIfAbsent(match.look().id(), match.look());
                if (prior != null) assertEquals(manifests.contentHash(prior), manifests.contentHash(match.look()),
                        "Catalog changed during the paired experiment");
            }

            started = System.nanoTime();
            FashionDatasetSearchResult baseline = frozenSearch(request, testCase.originalQuery(),
                    testCase.knowledgeQuery(), original.rawMatches(), knowledge.rawMatches());
            long baselineRankMs = elapsedMs(started);
            started = System.nanoTime();
            var rrf = FashionDualRecallFusionExperiment.shortlist(original.rawMatches(),
                    knowledge.rawMatches(), resolved, testCase.targetCategory(), ADMISSION_LIMIT);
            long rrfFusionMs = elapsedMs(started);
            started = System.nanoTime();
            FashionDatasetSearchResult trial = frozenSearch(request, testCase.originalQuery(), "",
                    rrf.admitted(), List.of());
            long trialRankMs = elapsedMs(started);
            List<String> baselineIds = ids(baseline.candidates());
            List<String> trialIds = ids(trial.candidates());
            verifyFinalPage(baseline, testCase.targetCategory());
            verifyFinalPage(trial, testCase.targetCategory());
            assertTrue(rrf.admitted().stream().map(FashionDualRecallComparisonLiveProbeTest::id)
                    .toList().containsAll(trialIds), "RRF final page escaped its admitted snapshot");
            var row = new LinkedHashMap<String, Object>();
            row.put("caseId", testCase.id());
            row.put("targetCategory", testCase.targetCategory());
            row.put("originalQuery", testCase.originalQuery());
            row.put("knowledgeQuery", testCase.knowledgeQuery());
            row.put("originalHits", lane(original.rawMatches(), resolved, testCase.targetCategory()));
            row.put("knowledgeHits", lane(knowledge.rawMatches(), resolved, testCase.targetCategory()));
            row.put("originalVectorDiagnostics", original.diagnostics());
            row.put("knowledgeVectorDiagnostics", knowledge.diagnostics());
            row.put("eligibleUnion", rrf.eligibleUnion());
            row.put("rrfAdmissionLimit", ADMISSION_LIMIT);
            row.put("rrfTrimmed", rrf.trimmed());
            row.put("rrfOverlapAdmitted", rrf.overlapAdmitted());
            row.put("rrfAdmittedIds", rrf.admitted().stream().map(FashionDualRecallComparisonLiveProbeTest::id).toList());
            row.put("rrfRanking", rrf.ranking());
            row.put("baselineFinalIds", baselineIds);
            row.put("rrfFinalIds", trialIds);
            row.put("baselineFinalCandidates", baseline.candidates());
            row.put("rrfFinalCandidates", trial.candidates());
            row.put("baselineRetrievalEvidence", baseline.retrievalEvidence());
            row.put("rrfRetrievalEvidence", trial.retrievalEvidence());
            row.put("lostBaselineFinalIds", baselineIds.stream().filter(id -> !trialIds.contains(id)).toList());
            row.put("introducedRrfFinalIds", trialIds.stream().filter(id -> !baselineIds.contains(id)).toList());
            row.put("finalSetChanged", !Set.copyOf(baselineIds).equals(Set.copyOf(trialIds)));
            row.put("finalOrderChanged", !baselineIds.equals(trialIds));
            row.put("vectorOriginalMs", originalMs);
            row.put("vectorKnowledgeMs", knowledgeMs);
            row.put("baselineRankMs", baselineRankMs);
            row.put("rrfRankMs", trialRankMs);
            row.put("rrfFusionMs", rrfFusionMs);
            row.put("baselineStructuredFallback", baseline.usedStructuredPool());
            row.put("rrfStructuredFallback", trial.usedStructuredPool());
            rows.add(row);
        }
        var report = new LinkedHashMap<String, Object>();
        report.put("version", "dual-recall-frozen-lanes-v2");
        report.put("createdAtUtc", Instant.now().toString());
        report.put("caseCount", rows.size());
        report.put("finalLimit", FINAL_LIMIT);
        report.put("admissionLimit", ADMISSION_LIMIT);
        report.put("rrfK", 60);
        report.put("embeddingModel", settings.getEmbeddingModel());
        report.put("embeddingDimensions", settings.getEmbeddingDimensions());
        report.put("strictReferenceVersion", settings.isStrictReferenceVersion());
        report.put("taxonomyVersion", FashionAnnotationGovernance.VERSION);
        report.put("rrfRankPolicy", "FIRST_OCCURRENCE_IN_HARD_FILTERED_LANE");
        report.put("timingScope", "One sample per case; local times include Mockito harness and JVM warm-up. Vector requests are shared by both strategies.");
        report.put("catalogSnapshot", catalog.values().stream().map(look -> Map.of(
                "look", look, "sourceContentHash", manifests.contentHash(look))).toList());
        report.put("comparison", "CURRENT_095_UNION vs RRF_TOP_30_WITH_SAME_095_BUSINESS_SCORES");
        report.put("qualityStatus", "UNJUDGED_REQUIRES_HUMAN_REVIEW");
        report.put("scope", "Public catalog vector fusion and deterministic rerank only; no SQL supplement, visual identification or expert model");
        report.put("summary", Map.of(
                "casesWithRrfTrimming", rows.stream().filter(row -> (int) row.get("rrfTrimmed") > 0).count(),
                "candidatesTrimmed", rows.stream().mapToInt(row -> (int) row.get("rrfTrimmed")).sum(),
                "casesWithFinalSetChange", rows.stream().filter(row -> (boolean) row.get("finalSetChanged")).count(),
                "casesWithFinalOrderChange", rows.stream().filter(row -> (boolean) row.get("finalOrderChanged")).count(),
                "vectorOriginalMsTotal", rows.stream().mapToLong(row -> (long) row.get("vectorOriginalMs")).sum(),
                "vectorKnowledgeMsTotal", rows.stream().mapToLong(row -> (long) row.get("vectorKnowledgeMs")).sum()));
        report.put("cases", rows);
        json.writerWithDefaultPrettyPrinter().writeValue(output.resolve("paired-report.json").toFile(), report);
        // Rehydrate the saved facts, then prove both rankings reproduce without any service call.
        verifyReplay(json.readTree(output.resolve("paired-report.json").toFile()));
    }

    private static void verifyFinalPage(FashionDatasetSearchResult result, String targetCategory) {
        assertEquals(FINAL_LIMIT, result.candidates().size());
        assertEquals(FINAL_LIMIT, Set.copyOf(ids(result.candidates())).size());
        assertTrue(result.candidates().stream().allMatch(c -> targetCategory.equals(c.categoryCode())));
        var selectedEvidence = result.retrievalEvidence().stream()
                .filter(e -> ids(result.candidates()).contains(e.candidateCode())).toList();
        assertEquals(FINAL_LIMIT, selectedEvidence.size());
        assertTrue(selectedEvidence.stream().allMatch(FashionCandidateRetrievalEvidence::hardMatched));
        assertEquals(0, result.structuredPoolHits());
        assertTrue(!result.usedStructuredPool());
    }

    private void verifyReplay(JsonNode report) {
        Map<Long, FashionReferenceLook> catalog = new LinkedHashMap<>();
        var manifests = new FashionReferenceVectorDocumentFactory();
        for (var entry : report.path("catalogSnapshot")) {
            var look = json.convertValue(entry.path("look"), FashionReferenceLook.class);
            assertEquals(entry.path("sourceContentHash").asText(), manifests.contentHash(look));
            catalog.put(look.id(), look);
        }
        for (var row : report.path("cases")) {
            String category = row.path("targetCategory").asText();
            var request = new FashionProductSearch(null, category, null, null, null, null, null, null, FINAL_LIMIT);
            var resolved = FashionQueryIntentResolver.resolve(request, FashionSearchScope.EXTERNAL_CANDIDATE);
            var original = replayLane(row.path("originalHits"), catalog);
            var knowledge = replayLane(row.path("knowledgeHits"), catalog);
            var rrf = FashionDualRecallFusionExperiment.shortlist(original, knowledge, resolved, category, ADMISSION_LIMIT);
            var baseline = frozenSearch(request, row.path("originalQuery").asText(),
                    row.path("knowledgeQuery").asText(), original, knowledge);
            var trial = frozenSearch(request, row.path("originalQuery").asText(), "", rrf.admitted(), List.of());
            assertEquals(row.path("baselineFinalIds"), json.valueToTree(ids(baseline.candidates())));
            assertEquals(row.path("rrfFinalIds"), json.valueToTree(ids(trial.candidates())));
        }
    }

    private static List<SemanticReferenceGarmentMatch> replayLane(JsonNode lane, Map<Long, FashionReferenceLook> catalog) {
        List<SemanticReferenceGarmentMatch> matches = new ArrayList<>();
        for (var hit : lane) {
            var look = catalog.get(hit.path("lookId").asLong());
            var garment = look.garments().stream().filter(g -> g.itemIndex() == hit.path("itemIndex").asInt())
                    .findFirst().orElseThrow();
            matches.add(new SemanticReferenceGarmentMatch(look, garment, hit.path("vectorScore").asDouble()));
        }
        return List.copyOf(matches);
    }

    private FashionDatasetSearchResult frozenSearch(FashionProductSearch request, String originalQuery,
            String knowledgeQuery, List<SemanticReferenceGarmentMatch> original,
            List<SemanticReferenceGarmentMatch> knowledge) {
        FashionReferenceSemanticSearchService frozen = mock(FashionReferenceSemanticSearchService.class);
        when(frozen.searchQualifiedGarments(eq(originalQuery), any(), anyInt()))
                .thenReturn(new FashionReferenceSemanticSearchService.GarmentSearchResult(
                        original, original, original.size(), true));
        if (!knowledgeQuery.isBlank()) {
            when(frozen.searchQualifiedGarments(eq(knowledgeQuery), any(), anyInt()))
                    .thenReturn(new FashionReferenceSemanticSearchService.GarmentSearchResult(
                            knowledge, knowledge, knowledge.size(), true));
        }
        @SuppressWarnings("unchecked") ObjectProvider<FashionReferenceSemanticSearchService> provider =
                mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(frozen);
        FashionReferenceService noSqlFallback = mock(FashionReferenceService.class);
        when(noSqlFallback.searchHard(any(), anyInt())).thenReturn(List.of());
        var candidates = new FashionDatasetCandidateService(noSqlFallback, provider);
        return knowledgeQuery.isBlank()
                ? candidates.searchForStyling(request, originalQuery, List.of(), Set.of())
                : candidates.searchForStyling(request, originalQuery, knowledgeQuery, List.of(), Set.of());
    }

    private static List<Map<String, Object>> lane(List<SemanticReferenceGarmentMatch> matches,
            FashionResolvedSearch resolved, String targetCategory) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (int index = 0; index < matches.size(); index++) {
            var match = matches.get(index);
            result.add(Map.of("rank", index + 1, "candidateId", id(match),
                    "lookId", match.look().id(), "itemIndex", match.garment().itemIndex(),
                    "vectorScore", match.score(), "category", match.garment().categoryCode(),
                    "hardMatched", targetCategory.equals(match.garment().categoryCode())
                            && resolved.matches(match.garment())));
        }
        return result;
    }

    private static List<String> ids(List<FashionExternalCandidate> values) {
        return values.stream().map(FashionExternalCandidate::candidateCode).toList();
    }

    private static String id(SemanticReferenceGarmentMatch match) {
        return "DATASET-" + match.look().referenceCode() + "-" + match.garment().itemIndex();
    }

    private static long elapsedMs(long started) { return (System.nanoTime() - started) / 1_000_000L; }

    private record Case(String id, String targetCategory, String originalQuery, String knowledgeQuery) { }
}
