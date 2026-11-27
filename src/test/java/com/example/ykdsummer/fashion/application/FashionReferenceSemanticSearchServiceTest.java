package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.fashion.config.FashionSemanticProperties;
import com.example.ykdsummer.fashion.domain.FashionReferenceGarment;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import com.example.ykdsummer.fashion.domain.SemanticReferenceGarmentMatch;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;
import com.example.ykdsummer.fashion.persistence.FashionReferenceRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

class FashionReferenceSemanticSearchServiceTest {

    @Test
    void appliesSubCategoryFilterForPantsWithoutIncludingShorts() {
        FashionReferenceRepository repository = mock(FashionReferenceRepository.class);
        VectorStore vectors = mock(VectorStore.class);
        FashionReferenceSemanticSearchService service = new FashionReferenceSemanticSearchService(
                repository, vectors, new FashionSemanticProperties());
        when(vectors.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());

        service.searchGarments("宽松裤", WardrobeSearchCriteria.from(
                "裤子", null, List.of(), null, null, List.of(), List.of(), null), 10);

        ArgumentCaptor<SearchRequest> request = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectors).similaritySearch(request.capture());
        String filter = request.getValue().getFilterExpression().toString();
        assertThat(filter).contains("CASUAL_PANTS", "CARGO_PANTS", "JEANS", "TROUSERS");
        assertThat(filter).doesNotContain("SHORTS", "DENIM_SHORTS", "SKIRT");
    }

    @Test
    void pushesNegativeSubCategoriesIntoTheVectorFilter() {
        FashionReferenceRepository repository = mock(FashionReferenceRepository.class);
        VectorStore vectors = mock(VectorStore.class);
        FashionReferenceSemanticSearchService service = new FashionReferenceSemanticSearchService(
                repository, vectors, new FashionSemanticProperties());
        when(vectors.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());

        service.searchGarments("下装但不要短裤", WardrobeSearchCriteria.from(
                "下装", null, List.of(), null, null, List.of(), List.of(), null,
                List.of("短裤", "牛仔短裤"), List.of(), List.of()), 10);

        ArgumentCaptor<SearchRequest> request = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectors).similaritySearch(request.capture());
        String filter = request.getValue().getFilterExpression().toString();
        assertThat(filter).contains("BOTTOM", "SHORTS", "DENIM_SHORTS", "NE");
    }

    @Test
    void pushesPositiveColorIntoTheVectorFilter() {
        FashionReferenceRepository repository = mock(FashionReferenceRepository.class);
        VectorStore vectors = mock(VectorStore.class);
        FashionReferenceSemanticSearchService service = new FashionReferenceSemanticSearchService(
                repository, vectors, new FashionSemanticProperties());
        when(vectors.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());

        service.searchGarments("白色T恤", WardrobeSearchCriteria.from(
                "T恤", "白色", List.of(), null, null, List.of(), List.of(), null), 5);

        ArgumentCaptor<SearchRequest> request = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectors).similaritySearch(request.capture());
        assertThat(request.getValue().getFilterExpression().toString())
                .contains("T_SHIRT")
                .contains("WHITE")
                .doesNotContain("SHORTS");
    }

    @Test
    void pushesPurpleColorIntoTheVectorFilter() {
        FashionReferenceRepository repository = mock(FashionReferenceRepository.class);
        VectorStore vectors = mock(VectorStore.class);
        FashionReferenceSemanticSearchService service = new FashionReferenceSemanticSearchService(
                repository, vectors, new FashionSemanticProperties());
        when(vectors.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());

        service.searchGarments("浅紫色衬衫", WardrobeSearchCriteria.from(
                "衬衫", "浅紫色", List.of(), null, null, List.of(), List.of(), null), 5);

        ArgumentCaptor<SearchRequest> request = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectors).similaritySearch(request.capture());
        assertThat(request.getValue().getFilterExpression().toString())
                .contains("SHIRT")
                .contains("LIGHT_PURPLE");
    }

    @Test
    void pushesDeepBrownDatasetColorIntoTheVectorFilter() {
        FashionReferenceRepository repository = mock(FashionReferenceRepository.class);
        VectorStore vectors = mock(VectorStore.class);
        FashionReferenceSemanticSearchService service = new FashionReferenceSemanticSearchService(
                repository, vectors, new FashionSemanticProperties());
        when(vectors.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());

        service.searchGarments("深棕色短袖上衣", WardrobeSearchCriteria.from(
                "上衣", "深棕色", List.of(), null, null, List.of(), List.of(), null), 5);

        ArgumentCaptor<SearchRequest> request = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectors).similaritySearch(request.capture());
        assertThat(request.getValue().getFilterExpression().toString())
                .contains("TOP")
                .contains("DARK_BROWN");
    }

    @Test
    void fallsBackToStructuredMysqlGarmentsWhenQdrantIsUnavailable() {
        FashionReferenceRepository repository = mock(FashionReferenceRepository.class);
        VectorStore vectors = mock(VectorStore.class);
        FashionReferenceSemanticSearchService service = new FashionReferenceSemanticSearchService(
                repository, vectors, new FashionSemanticProperties());
        FashionReferenceLook look = look();
        when(vectors.similaritySearch(any(SearchRequest.class)))
                .thenThrow(new IllegalStateException("qdrant unavailable"));
        when(repository.activeLooks(2000)).thenReturn(List.of(look));

        List<SemanticReferenceGarmentMatch> result = service.searchGarments(
                "浅灰色宽松短袖", WardrobeSearchCriteria.from(
                        "上衣", null, List.of(), null, null, List.of(), List.of(), null), 10);

        assertThat(result).singleElement().satisfies(match -> {
            assertThat(match.look().id()).isEqualTo(8L);
            assertThat(match.garment().categoryCode()).isEqualTo("TOP");
            assertThat(match.score()).isEqualTo(-1d);
        });
    }

    @Test
    void diagnosticSearchReportsVectorFailureWithoutDisguisingMysqlRowsAsVectorHits() {
        FashionReferenceRepository repository = mock(FashionReferenceRepository.class);
        VectorStore vectors = mock(VectorStore.class);
        FashionReferenceSemanticSearchService service = new FashionReferenceSemanticSearchService(
                repository, vectors, new FashionSemanticProperties());
        when(vectors.similaritySearch(any(SearchRequest.class)))
                .thenThrow(new IllegalStateException("qdrant unavailable"));

        FashionReferenceSemanticSearchService.GarmentSearchResult result = service.searchGarmentsWithDiagnostics(
                "浅灰色宽松短袖", WardrobeSearchCriteria.from(
                        "上衣", null, List.of(), null, null, List.of(), List.of(), null), 10);

        assertThat(result.semanticAvailable()).isFalse();
        assertThat(result.vectorHits()).isZero();
        assertThat(result.rawMatches()).isEmpty();
        assertThat(result.hardMatches()).isEmpty();
        verifyNoInteractions(repository);
    }

    @Test
    void revalidatesRepeatedGarmentQueriesRatherThanReusingStaleCatalogFacts() {
        FashionReferenceRepository repository = mock(FashionReferenceRepository.class);
        VectorStore vectors = mock(VectorStore.class);
        FashionReferenceSemanticSearchService service = new FashionReferenceSemanticSearchService(
                repository, vectors, new FashionSemanticProperties());
        when(vectors.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());
        WardrobeSearchCriteria criteria = WardrobeSearchCriteria.from(
                "上衣", null, List.of(), null, null, List.of(), List.of(), null);

        assertThat(service.searchGarments("白色短袖上衣", criteria, 5)).isEmpty();
        assertThat(service.searchGarments("白色短袖上衣", criteria, 5)).isEmpty();

        verify(vectors, org.mockito.Mockito.times(2)).similaritySearch(any(SearchRequest.class));
    }

    @Test void qualifiedLanePushesCategoryBeforeVectorTruncationAndDoesNotDropSecondaryColors() {
        var repository = mock(FashionReferenceRepository.class); var vectors = mock(VectorStore.class);
        var service = new FashionReferenceSemanticSearchService(repository, vectors, new FashionSemanticProperties());
        when(vectors.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());
        service.searchQualifiedGarments("白色上衣", WardrobeSearchCriteria.from("上衣", "白色", List.of(), null, null, List.of(), List.of(), null), 6);
        var request = ArgumentCaptor.forClass(SearchRequest.class); verify(vectors).similaritySearch(request.capture());
        assertThat(request.getValue().getFilterExpression().toString()).contains("TOP").doesNotContain("colorPrimary");
    }

    @Test void strictVersionDiagnosticsDistinguishLegacyRejectionFromSuccessfulRecall() {
        var repository = mock(FashionReferenceRepository.class); var vectors = mock(VectorStore.class);
        var settings = new FashionSemanticProperties(); settings.setStrictReferenceVersion(true);
        settings.setCollectionName("versioned-catalog");
        var service = new FashionReferenceSemanticSearchService(repository, vectors, settings);
        var look = look();
        var docs = new FashionReferenceVectorDocumentFactory();
        var valid = docs.garmentDocument(look, look.garments().getFirst());
        var legacy = new org.springframework.ai.document.Document("legacy", "旧上衣", java.util.Map.of(
                "referenceLookId", 8L, "itemIndex", 1));
        when(repository.findActiveByIds(any())).thenReturn(List.of(look));
        when(vectors.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(legacy));
        var criteria = WardrobeSearchCriteria.from("上衣", null, List.of(), null, null, List.of(), List.of(), null);
        var rejected = service.searchQualifiedGarments("上衣", criteria, 6);
        assertThat(rejected.semanticAvailable()).isTrue();
        assertThat(rejected.rawMatches()).isEmpty();
        assertThat(rejected.diagnostics().returnedDocuments()).isEqualTo(1);
        assertThat(rejected.diagnostics().provenanceRejected()).isEqualTo(1);
        when(vectors.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(valid));
        var accepted = service.searchQualifiedGarments("上衣", criteria, 6);
        assertThat(accepted.rawMatches()).hasSize(1);
        assertThat(accepted.diagnostics().versionAccepted()).isEqualTo(1);
        assertThat(accepted.diagnostics().provenanceRejected()).isZero();
        assertThat(accepted.diagnostics().collection()).isEqualTo("versioned-catalog");
    }

    @Test void diagnosticHardFilteringDoesNotCountWrongCategoryAsAVersionProblem() {
        var repository = mock(FashionReferenceRepository.class); var vectors = mock(VectorStore.class);
        var service = new FashionReferenceSemanticSearchService(repository, vectors, new FashionSemanticProperties());
        var look = look();
        when(repository.findActiveByIds(any())).thenReturn(List.of(look));
        when(vectors.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(
                new FashionReferenceVectorDocumentFactory().garmentDocument(look, look.garments().getFirst())));
        var result = service.searchGarmentsWithDiagnostics("裤子", WardrobeSearchCriteria.from("下装", null,
                List.of(), null, null, List.of(), List.of(), null), 6);
        assertThat(result.diagnostics().versionAccepted()).isEqualTo(1);
        assertThat(result.diagnostics().provenanceRejected()).isZero();
        assertThat(result.diagnostics().hardCriteriaRejected()).isEqualTo(1);
        assertThat(result.hardMatches()).isEmpty();
    }

    private static FashionReferenceLook look() {
        FashionReferenceGarment top = new FashionReferenceGarment(
                1L, 8L, 1, "浅灰色宽松短袖", "TOP", "T_SHIRT", "MENS", "LIGHT_GRAY",
                List.of(), List.of(), List.of("MINIMAL"), "RELAXED", "SOLID", "H_LINE",
                "REGULAR", List.of("COTTON"), List.of("SUMMER"), List.of("DAILY"), 1,
                "FULL", new BigDecimal("0.95"), new BigDecimal("0.95"), "{}");
        return new FashionReferenceLook(8L, "look-8", "浅灰短袖穿搭", "img_public0001", 1,
                "image/png", "look.png", "", "LOCAL_IMPORT", "LOCAL_DEVELOPMENT_ONLY",
                "a".repeat(64), "", "1.0.0", "{}", "ACTIVE", List.of(top),
                Instant.now(), Instant.now());
    }
}
