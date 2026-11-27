package com.example.ykdsummer.fashion.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionCatalogService;
import com.example.ykdsummer.fashion.application.FashionDatasetCandidateService;
import com.example.ykdsummer.fashion.application.FashionDatasetSearchResult;
import com.example.ykdsummer.fashion.application.FashionExternalSelectionStore;
import com.example.ykdsummer.fashion.application.FashionQueryRefinementService;
import com.example.ykdsummer.fashion.application.FashionSearchContextStore;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionProduct;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.domain.FashionQueryConflict;
import com.example.ykdsummer.fashion.domain.FashionQueryPredicate;
import com.example.ykdsummer.fashion.domain.FashionSearchRelaxations;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

class FashionCatalogToolsCallbackTest {

    @Test
    void searchesOnlyPublishedCatalogCandidatesWithStructuredFilters() {
        FashionCatalogService catalog = mock(FashionCatalogService.class);
        when(catalog.searchActiveProducts(any())).thenReturn(List.of(product()));
        FashionCatalogTools tools = new FashionCatalogTools(catalog, AiTraceLogger.disabled());

        String result = callback(tools, "search_fashion_products").call("""
                {"categoryCode":"T恤","styleTag":"简约","occasionTag":"通勤","maxPrice":200,"limit":4,
                 "sourceScope":"EXTERNAL_CANDIDATE"}
                """);

        ArgumentCaptor<FashionProductSearch> search = ArgumentCaptor.forClass(FashionProductSearch.class);
        verify(catalog).searchActiveProducts(search.capture());
        assertThat(search.getValue().categoryCode()).isEqualTo("T_SHIRT");
        assertThat(search.getValue().styleTag()).isEqualTo("简约");
        assertThat(search.getValue().occasionTag()).isEqualTo("通勤");
        assertThat(search.getValue().maxPrice()).isEqualByComparingTo("200");
        assertThat(result).contains("UNX-TEE-WHITE", "基础白色棉质 T 恤", "¥129", "简约");
    }

    @Test
    void normalizesPantsAndShortsAsDifferentExternalSearchScopes() {
        FashionCatalogService catalog = mock(FashionCatalogService.class);
        when(catalog.searchActiveProducts(any())).thenReturn(List.of());
        FashionDatasetCandidateService dataset = mock(FashionDatasetCandidateService.class);
        when(dataset.search(any())).thenReturn(List.of());
        FashionCatalogTools tools = new FashionCatalogTools(catalog, dataset, new ToolArtifactCollector(),
                AiTraceLogger.disabled(), new com.example.ykdsummer.fashion.application.FashionSearchScopeResolver(), false);

        callback(tools, "search_fashion_products").call(
                "{\"categoryCode\":\"裤子\",\"sourceScope\":\"EXTERNAL_CANDIDATE\"}");
        callback(tools, "search_fashion_products").call(
                "{\"categoryCode\":\"短裤\",\"sourceScope\":\"EXTERNAL_CANDIDATE\"}");

        ArgumentCaptor<FashionProductSearch> search = ArgumentCaptor.forClass(FashionProductSearch.class);
        verify(dataset, org.mockito.Mockito.times(2)).search(search.capture());
        assertThat(search.getAllValues()).extracting(FashionProductSearch::categoryCode)
                .containsExactly("PANTS", "SHORTS");
    }

    @Test
    void appliesAFollowUpColorCorrectionToThePreviousExternalSearch() {
        FashionCatalogService catalog = mock(FashionCatalogService.class);
        FashionDatasetCandidateService dataset = mock(FashionDatasetCandidateService.class);
        when(dataset.search(any())).thenReturn(List.of());
        ToolArtifactCollector collector = new ToolArtifactCollector();
        FashionCatalogTools tools = new FashionCatalogTools(catalog, dataset, collector,
                AiTraceLogger.disabled(), new com.example.ykdsummer.fashion.application.FashionSearchScopeResolver(),
                new FashionSearchContextStore(), new FashionQueryRefinementService(), false);
        collector.begin("user-refinement");

        callback(tools, "search_fashion_products").call(
                "{\"categoryCode\":\"裤子\",\"keyword\":\"宽松裤\",\"sourceScope\":\"EXTERNAL_CANDIDATE\"}");
        callback(tools, "search_fashion_products").call(
                "{\"keyword\":\"换成黑色\",\"sourceScope\":\"EXTERNAL_CANDIDATE\"}");

        ArgumentCaptor<FashionProductSearch> search = ArgumentCaptor.forClass(FashionProductSearch.class);
        verify(dataset, org.mockito.Mockito.times(2)).search(search.capture());
        FashionProductSearch refined = search.getAllValues().get(1);
        assertThat(refined.categoryCode()).isEqualTo("PANTS");
        assertThat(refined.color()).isEqualTo("BLACK");
        assertThat(refined.keyword()).contains("宽松裤", "换成黑色");
        collector.finish();
    }

    @Test
    void carriesNegativeShortsConstraintIntoTheExternalCandidateSearch() {
        FashionCatalogService catalog = mock(FashionCatalogService.class);
        FashionDatasetCandidateService dataset = mock(FashionDatasetCandidateService.class);
        when(dataset.search(any())).thenReturn(List.of());
        ToolArtifactCollector collector = new ToolArtifactCollector();
        FashionCatalogTools tools = new FashionCatalogTools(catalog, dataset, collector,
                AiTraceLogger.disabled(), new com.example.ykdsummer.fashion.application.FashionSearchScopeResolver(),
                new FashionSearchContextStore(), new FashionQueryRefinementService(), false);
        collector.begin("external-negative");

        callback(tools, "search_fashion_products").call(
                "{\"categoryCode\":\"下装\",\"keyword\":\"下装\",\"sourceScope\":\"EXTERNAL_CANDIDATE\"}");
        callback(tools, "search_fashion_products").call(
                "{\"keyword\":\"不要短裤\",\"sourceScope\":\"EXTERNAL_CANDIDATE\"}");

        ArgumentCaptor<FashionProductSearch> search = ArgumentCaptor.forClass(FashionProductSearch.class);
        verify(dataset, org.mockito.Mockito.times(2)).search(search.capture());
        FashionProductSearch refined = search.getAllValues().get(1);
        assertThat(refined.categoryCode()).isEqualTo("BOTTOM");
        assertThat(refined.exclusions().categoryCodes()).contains("SHORTS", "DENIM_SHORTS");
        collector.finish();
    }

    @Test
    void passesOnlyExplicitRelaxationApprovalToTheDatasetSearch() {
        FashionCatalogService catalog = mock(FashionCatalogService.class);
        FashionDatasetCandidateService dataset = mock(FashionDatasetCandidateService.class);
        when(dataset.search(any())).thenReturn(List.of());
        ToolArtifactCollector collector = new ToolArtifactCollector();
        FashionCatalogTools tools = new FashionCatalogTools(catalog, dataset, collector,
                AiTraceLogger.disabled(), new com.example.ykdsummer.fashion.application.FashionSearchScopeResolver(),
                new FashionSearchContextStore(), new FashionQueryRefinementService(), false);
        collector.begin("relaxation-approval");

        callback(tools, "search_fashion_products").call(
                "{\"keyword\":\"黑色宽松裤\",\"sourceScope\":\"EXTERNAL_CANDIDATE\"}");
        callback(tools, "search_fashion_products").call(
                "{\"keyword\":\"颜色可以相近\",\"sourceScope\":\"EXTERNAL_CANDIDATE\"}");

        ArgumentCaptor<FashionProductSearch> search = ArgumentCaptor.forClass(FashionProductSearch.class);
        verify(dataset, org.mockito.Mockito.times(2)).search(search.capture());
        assertThat(search.getAllValues().get(0).allowedRelaxations()).isEmpty();
        assertThat(search.getAllValues().get(1).allowedRelaxations())
                .containsExactly(FashionSearchRelaxations.COLOR_TONE);
        collector.finish();
    }

    @Test
    void tellsTheModelNotToInventProductsWhenNoCandidateExists() {
        FashionCatalogService catalog = mock(FashionCatalogService.class);
        when(catalog.searchActiveProducts(any())).thenReturn(List.of());

        String result = callback(new FashionCatalogTools(catalog, AiTraceLogger.disabled()), "search_fashion_products")
                .call("{\"categoryCode\":\"JACKET\",\"sourceScope\":\"EXTERNAL_CANDIDATE\"}");

        assertThat(result).contains("没有符合条件", "不要编造商品");
    }

    @Test
    void asksForClarificationWithoutSearchingCatalogOrClaimingInventoryIsEmpty() {
        FashionCatalogService catalog = mock(FashionCatalogService.class);
        FashionDatasetCandidateService dataset = mock(FashionDatasetCandidateService.class);
        FashionQueryConflict conflict = new FashionQueryConflict(
                FashionQueryPredicate.Attribute.SLEEVE, List.of("LONG_SLEEVE"),
                List.of("长袖", "长袖"), "SAME_VALUE_INCLUDED_AND_EXCLUDED");
        when(dataset.searchWithDiagnostics(any())).thenReturn(new FashionDatasetSearchResult(
                List.of(), "要长袖，不要长袖上衣", "TOP", 0, 0, 0, 0,
                0, 0, false, List.of(), true, 0, java.util.Set.of(), List.of(conflict)));
        FashionCatalogTools tools = new FashionCatalogTools(catalog, dataset, new ToolArtifactCollector(),
                AiTraceLogger.disabled(), new com.example.ykdsummer.fashion.application.FashionSearchScopeResolver(),
                true);

        String result = callback(tools, "search_fashion_products").call(
                "{\"keyword\":\"要长袖，不要长袖上衣\",\"sourceScope\":\"EXTERNAL_CANDIDATE\"}");

        assertThat(result).contains("条件存在冲突", "袖长", "长袖", "请明确", "不会执行外部候选检索")
                .doesNotContain("没有符合条件", "可放宽条件");
        verify(dataset).searchWithDiagnostics(any());
        verifyNoInteractions(catalog);
    }

    @Test
    void returnsCleanDatasetCandidatesWithoutInventingPriceOrLinks() {
        FashionCatalogService catalog = mock(FashionCatalogService.class);
        when(catalog.searchActiveProducts(any())).thenReturn(List.of());
        FashionDatasetCandidateService dataset = mock(FashionDatasetCandidateService.class);
        when(dataset.search(any())).thenReturn(List.of(new FashionExternalCandidate(
                "DATASET-LOOK-8-1", "浅灰色宽松短袖T恤", "TOP", "T_SHIRT", "UNISEX", "LIGHT_GRAY",
                List.of(), List.of("MINIMAL", "CASUAL"), List.of("SUMMER"), List.of("DAILY"), "RELAXED",
                "SOLID", 1, "look-8", 8L, 1, 0.82, "img_cutout001", 1, "image/png", "", "a".repeat(64))));

        String result = callback(new FashionCatalogTools(catalog, dataset, new ToolArtifactCollector(),
                AiTraceLogger.disabled()), "search_fashion_products").call(
                        "{\"keyword\":\"灰色短袖\",\"sourceScope\":\"EXTERNAL_CANDIDATE\"}");

        assertThat(result).contains("外部图片候选", "浅灰色宽松短袖T恤", "不是实时电商商品", "不含价格");
        assertThat(result).doesNotContain("¥", "，链接");
    }

    @Test
    void returnsCatalogImagesAsServerVerifiableClickableCandidates() {
        FashionCatalogService catalog = mock(FashionCatalogService.class);
        FashionDatasetCandidateService dataset = mock(FashionDatasetCandidateService.class);
        FashionExternalCandidate candidate = new FashionExternalCandidate(
                "DATASET-CLICK-1", "浅灰色宽松短袖T恤", "TOP", "T_SHIRT", "UNISEX", "LIGHT_GRAY",
                List.of(), List.of("MINIMAL"), List.of("SUMMER"), List.of("DAILY"), "RELAXED",
                "SOLID", 1, "look-click", 801L, 1, 0.82, "img_click001", 1, "image/png", "", "d".repeat(64));
        when(dataset.search(any())).thenReturn(List.of(candidate));
        when(dataset.image(candidate)).thenReturn(Optional.of(new byte[]{1, 2, 3}));
        ToolArtifactCollector collector = new ToolArtifactCollector();
        FashionExternalSelectionStore selections = new FashionExternalSelectionStore();
        FashionCatalogTools tools = new FashionCatalogTools(catalog, dataset, collector,
                AiTraceLogger.disabled(), new com.example.ykdsummer.fashion.application.FashionSearchScopeResolver(),
                new com.example.ykdsummer.fashion.application.FashionSearchContextStore(),
                new com.example.ykdsummer.fashion.application.FashionQueryRefinementService(), false, selections);
        collector.begin("local-web:clickable-candidates");

        callback(tools, "search_fashion_products").call(
                "{\"categoryCode\":\"上衣\",\"sourceScope\":\"EXTERNAL_CANDIDATE\"}");

        var artifact = collector.finishSnapshot().artifacts().getFirst();
        assertThat(artifact.selectionRank()).isEqualTo(1);
        assertThat(artifact.selectionAction().type()).isEqualTo("CATALOG_CANDIDATE");
        assertThat(artifact.selectionAction().candidateId()).isEqualTo(candidate.candidateCode());
        assertThat(selections.currentRecommendation("local-web:clickable-candidates").orElseThrow().options())
                .extracting(FashionExternalSelectionStore.RecommendationOption::candidateCode)
                .containsExactly(candidate.candidateCode());
    }

    @Test
    void keepsTheRealProductCatalogDisabledForTheImageOnlyPhase() {
        FashionCatalogService catalog = mock(FashionCatalogService.class);
        FashionDatasetCandidateService dataset = mock(FashionDatasetCandidateService.class);
        when(dataset.search(any())).thenReturn(List.of(new FashionExternalCandidate(
                "DATASET-LOOK-9-1", "黑色宽松裤", "BOTTOM", "STRAIGHT_PANTS", "UNISEX", "黑色",
                List.of(), List.of("CASUAL"), List.of("SUMMER"), List.of("DAILY"), "RELAXED",
                "SOLID", 1, "look-9", 9L, 1, 0.81, "img_cutout002", 1, "image/png", "", "b".repeat(64))));

        String result = callback(new FashionCatalogTools(catalog, dataset, new ToolArtifactCollector(),
                AiTraceLogger.disabled(), new com.example.ykdsummer.fashion.application.FashionSearchScopeResolver(), false),
                "search_fashion_products").call(
                        "{\"keyword\":\"黑色宽松裤\",\"sourceScope\":\"EXTERNAL_CANDIDATE\"}");

        verifyNoInteractions(catalog);
        assertThat(result).contains("外部图片候选", "黑色宽松裤", "不含价格").doesNotContain("¥", "，链接");
    }

    @Test
    void explainsThatPriceFiltersAreDeferredInImageOnlyMode() {
        FashionCatalogService catalog = mock(FashionCatalogService.class);
        FashionDatasetCandidateService dataset = mock(FashionDatasetCandidateService.class);
        when(dataset.search(any())).thenReturn(List.of(new FashionExternalCandidate(
                "DATASET-LOOK-10-1", "白色短袖", "TOP", "T_SHIRT", "UNISEX", "白色",
                List.of(), List.of("CASUAL"), List.of("SUMMER"), List.of("DAILY"), "REGULAR",
                "SOLID", 1, "look-10", 10L, 1, 0.79, "img_cutout003", 1, "image/png", "", "c".repeat(64))));

        String result = callback(new FashionCatalogTools(catalog, dataset, new ToolArtifactCollector(),
                AiTraceLogger.disabled(), new com.example.ykdsummer.fashion.application.FashionSearchScopeResolver(), false),
                "search_fashion_products").call(
                        "{\"keyword\":\"白色短袖\",\"maxPrice\":200,\"sourceScope\":\"EXTERNAL_CANDIDATE\"}");

        assertThat(result).contains("价格条件暂未生效", "没有价格").doesNotContain("¥", "，链接");
        verifyNoInteractions(catalog);
    }

    @Test
    void refusesToSearchWhenTheSourceScopeIsNotExternal() {
        FashionCatalogService catalog = mock(FashionCatalogService.class);
        FashionCatalogTools tools = new FashionCatalogTools(catalog, AiTraceLogger.disabled());

        String result = callback(tools, "search_fashion_products").call(
                "{\"keyword\":\"灰色短袖\",\"sourceScope\":\"PERSONAL_WARDROBE\"}");

        assertThat(result).contains("sourceScope=EXTERNAL_CANDIDATE");
        org.mockito.Mockito.verifyNoInteractions(catalog);
    }

    private static FashionProduct product() {
        return new FashionProduct(1L, "UNX-TEE-WHITE", "基础白色棉质 T 恤", "YKD Basics", "TOP", "T_SHIRT",
                "UNISEX", "白色", List.of(), List.of("简约", "休闲"), List.of("春夏"), List.of("通勤"), "棉", "常规",
                "纯色", new BigDecimal("129"), "CNY", "ACTIVE", 100, "SEED_CATALOG", "", "", "基础款", "",
                Instant.now(), Instant.now());
    }

    private static ToolCallback callback(Object tools, String name) {
        return java.util.Arrays.stream(ToolCallbacks.from(tools))
                .filter(callback -> callback.getToolDefinition().name().equals(name))
                .findFirst()
                .orElseThrow();
    }
}
