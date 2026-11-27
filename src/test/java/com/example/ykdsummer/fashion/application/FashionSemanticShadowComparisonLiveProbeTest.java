package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.config.FashionSemanticProperties;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.domain.FashionQueryIntentResolver;
import com.example.ykdsummer.fashion.domain.FashionResolvedSearch;
import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import com.example.ykdsummer.fashion.domain.SemanticReferenceGarmentMatch;
import com.example.ykdsummer.fashion.persistence.FashionReferenceRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.qdrant.client.QdrantClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;

/** Read-only paired retrieval comparison. It does not update either collection. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.shadow.compare.live", matches = "true")
@SpringBootTest(
        properties = {
                "ilink.enabled=false",
                "app.persistence.enabled=true",
                "app.persistence.redis.enabled=false",
                "app.admin.enabled=false",
                "app.fashion.semantic.enabled=true",
                "app.fashion.reference.enabled=true",
                "app.fashion.reference.import-enabled=false",
                "app.storefront.enabled=false",
                "app.local-chat.enabled=false"
        },
        webEnvironment = SpringBootTest.WebEnvironment.NONE
)
class FashionSemanticShadowComparisonLiveProbeTest {
    private static final String DEFAULT_SHADOW = "ykd_fashion_wardrobe_v11_shadow_20260805_r2";
    private static final Path DEFAULT_QUERIES = Path.of(
            "outputs/fashion-rag-v1-closeout-20260805/phase6-independent-holdout-v2-queries-40.json");
    private static final Path DEFAULT_REPORT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase11-shadow-index/paired-retrieval-report.json");

    @Autowired private FashionReferenceSemanticSearchService servingSearch;
    @Autowired private FashionReferenceRepository references;
    @Autowired private FashionSemanticProperties properties;
    @Autowired private QdrantClient qdrant;
    @Autowired @Qualifier("fashionEmbeddingModel") private EmbeddingModel embeddings;
    @Autowired private ObjectMapper objectMapper;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private com.example.ykdsummer.fashion.runtime.FashionReferenceIndexDispatcher referenceDispatcher;
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private com.example.ykdsummer.fashion.runtime.FashionSemanticIndexDispatcher wardrobeDispatcher;

    @Test
    void comparesServingAndShadowWithoutTrafficSwitch() throws Exception {
        String shadowName = System.getProperty("fashion.rag.v11.shadow.collection", DEFAULT_SHADOW).strip();
        Path queryPath = Path.of(System.getProperty("fashion.rag.v11.shadow.queries",
                DEFAULT_QUERIES.toString())).toAbsolutePath().normalize();
        Path reportPath = Path.of(System.getProperty("fashion.rag.v11.shadow.comparison.report",
                DEFAULT_REPORT.toString())).toAbsolutePath().normalize();
        assertThat(qdrant.collectionExistsAsync(shadowName).get()).isTrue();

        VectorStore shadowStore = QdrantVectorStore.builder(qdrant, embeddings)
                .collectionName(shadowName)
                .initializeSchema(false)
                .build();
        FashionSemanticProperties shadowProperties = new FashionSemanticProperties();
        org.springframework.beans.BeanUtils.copyProperties(properties, shadowProperties);
        shadowProperties.setCollectionName(shadowName);
        FashionReferenceSemanticSearchService shadowSearch =
                new FashionReferenceSemanticSearchService(references, shadowStore, shadowProperties);

        JsonNode queries = objectMapper.readTree(queryPath.toFile());
        assertThat(queries.isArray()).isTrue();
        List<Map<String, Object>> rows = new ArrayList<>();
        int top1Changed = 0;
        int emptyRegressions = 0;
        int semanticUnavailable = 0;
        int lowOverlap = 0;
        for (JsonNode queryNode : queries) {
            String query = queryNode.path("query").asText();
            String category = queryNode.path("category").asText();
            FashionProductSearch request = new FashionProductSearch(
                    "", category, null, null, null, null, null, null, 5);
            // This is an index comparison: target-category filters are already
            // structured. Anchor text stays in the embedding query, rather than
            // becoming a hard color/material requirement on the companion.
            FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(request,
                    FashionSearchScope.PUBLIC_REFERENCE);
            // Match the website's production lane: filter the target family in
            // Qdrant before top-K, so an anchor description cannot consume the
            // entire page with the wrong garment family.
            var serving = servingSearch.searchQualifiedGarments(query, resolved.criteria(), 5);
            var shadow = shadowSearch.searchQualifiedGarments(query, resolved.criteria(), 5);
            List<String> servingTop5 = keys(serving.hardMatches());
            List<String> shadowTop5 = keys(shadow.hardMatches());
            boolean changed = !first(servingTop5).equals(first(shadowTop5));
            boolean emptyRegression = !servingTop5.isEmpty() && shadowTop5.isEmpty();
            double overlap = overlap(servingTop5, shadowTop5);
            if (changed) top1Changed++;
            if (emptyRegression) emptyRegressions++;
            if (!serving.semanticAvailable() || !shadow.semanticAvailable()) semanticUnavailable++;
            if (overlap < 0.4d) lowOverlap++;

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("query", query);
            row.put("category", category);
            row.put("group", queryNode.path("group").asText());
            row.put("criteria", resolved.criteria().summary());
            row.put("servingTop5", servingTop5);
            row.put("shadowTop5", shadowTop5);
            row.put("top1Changed", changed);
            row.put("emptyRegression", emptyRegression);
            row.put("top5Overlap", overlap);
            row.put("servingSemanticAvailable", serving.semanticAvailable());
            row.put("shadowSemanticAvailable", shadow.semanticAvailable());
            row.put("servingVectorDiagnostics", serving.diagnostics());
            row.put("shadowVectorDiagnostics", shadow.diagnostics());
            row.put("vectorFilter", FashionReferenceSemanticSearchService.qualifiedGarmentFilter(resolved.criteria()));
            if (shadowTop5.isEmpty()) {
                row.put("emptyRawCategories", shadowStore.similaritySearch(org.springframework.ai.vectorstore.SearchRequest.builder()
                    .query(query).topK(5).similarityThreshold(properties.getSimilarityThreshold())
                    .filterExpression(FashionQdrantFilters.expression(FashionReferenceSemanticSearchService.qualifiedGarmentFilter(resolved.criteria()))).build())
                    .stream().map(d->Map.of("category",d.getMetadata().get("categoryCode"),"subcategory",d.getMetadata().get("subCategoryCode"))).toList());
            }
            rows.add(row);
        }

        Map<String, Object> output = new LinkedHashMap<>();
        output.put("generatedAt", Instant.now().toString());
        output.put("servingCollection", properties.getCollectionName());
        output.put("shadowCollection", shadowName);
        output.put("queryCount", rows.size());
        output.put("top1Changed", top1Changed);
        output.put("emptyRegressions", emptyRegressions);
        output.put("semanticUnavailable", semanticUnavailable);
        output.put("top5OverlapBelow40Percent", lowOverlap);
        output.put("trafficSwitched", false);
        output.put("rows", rows);
        Files.createDirectories(reportPath.getParent());
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(reportPath.toFile(), output);

        assertThat(rows).hasSize(queries.size());
        assertThat(semanticUnavailable).isZero();
        assertThat(emptyRegressions).isZero();
        for (var row : rows) {
            assertThat((List<?>) row.get("shadowTop5")).as("New index must supply actual compatible vector hits: %s", row.get("query")).isNotEmpty();
            assertThat(((FashionReferenceSemanticSearchService.VectorDiagnostics) row.get("shadowVectorDiagnostics")).provenanceRejected()).isZero();
        }
    }

    private static List<String> keys(List<SemanticReferenceGarmentMatch> matches) {
        return matches.stream().map(match -> match.look().id() + ":" + match.garment().itemIndex()).toList();
    }

    private static String first(List<String> values) {
        return values.isEmpty() ? "" : values.getFirst();
    }

    private static double overlap(List<String> left, List<String> right) {
        Set<String> union = new LinkedHashSet<>(left);
        union.addAll(right);
        if (union.isEmpty()) return 1d;
        Set<String> intersection = new LinkedHashSet<>(left);
        intersection.retainAll(right);
        return (double) intersection.size() / union.size();
    }
}
