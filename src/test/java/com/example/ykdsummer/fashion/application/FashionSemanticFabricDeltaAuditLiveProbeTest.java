package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.config.FashionSemanticProperties;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.domain.FashionQueryIntentResolver;
import com.example.ykdsummer.fashion.domain.FashionReferenceGarment;
import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import com.example.ykdsummer.fashion.domain.SemanticReferenceGarmentMatch;
import com.example.ykdsummer.fashion.persistence.FashionReferenceRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

/** Read-only image audit for retrieval deltas introduced by fabric-aware vectors. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.fabric.delta.audit.live", matches = "true")
@SpringBootTest(properties = {
        "ilink.enabled=false",
        "app.persistence.enabled=true",
        "app.persistence.redis.enabled=false",
        "app.admin.enabled=false",
        "app.reminder.enabled=false",
        "app.fashion.semantic.enabled=true",
        "app.fashion.reference.enabled=true",
        "app.fashion.reference.import-enabled=false",
        "spring.main.web-application-type=none"
}, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class FashionSemanticFabricDeltaAuditLiveProbeTest {
    private static final Path DEFAULT_QUERIES = Path.of(
            "outputs/fashion-rag-v1-closeout-20260805/phase6-independent-holdout-v2-queries-40.json");
    private static final Path DEFAULT_OUTPUT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase19-shadow-r6/fabric-delta-audit");

    @Autowired private FashionReferenceSemanticSearchService servingSearch;
    @Autowired private FashionReferenceRepository references;
    @Autowired private FashionReferenceService referenceService;
    @Autowired private FashionSemanticProperties properties;
    @Autowired private io.qdrant.client.QdrantClient qdrant;
    @Autowired @Qualifier("fashionEmbeddingModel") private EmbeddingModel embeddings;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void exportsChangedRetrievalImagesAndEffectiveFabricFacts() throws Exception {
        String shadowName = System.getProperty("fashion.rag.v11.shadow.collection",
                "ykd_fashion_wardrobe_v11_shadow_20260806_r6").strip();
        Path queriesPath = Path.of(System.getProperty("fashion.rag.v11.shadow.queries",
                DEFAULT_QUERIES.toString())).toAbsolutePath().normalize();
        Path output = Path.of(System.getProperty("fashion.rag.v11.fabric.delta.audit.output",
                DEFAULT_OUTPUT.toString())).toAbsolutePath().normalize();
        assertThat(qdrant.collectionExistsAsync(shadowName).get()).isTrue();
        Files.createDirectories(output.resolve("images"));

        VectorStore shadowStore = QdrantVectorStore.builder(qdrant, embeddings)
                .collectionName(shadowName).initializeSchema(false).build();
        FashionReferenceSemanticSearchService shadowSearch =
                new FashionReferenceSemanticSearchService(references, shadowStore, properties);
        JsonNode queries = objectMapper.readTree(queriesPath.toFile());
        List<Map<String, Object>> changedRows = new ArrayList<>();
        Set<String> exported = new LinkedHashSet<>();
        for (JsonNode queryNode : queries) {
            String query = queryNode.path("query").asText();
            String category = queryNode.path("category").asText();
            var resolved = FashionQueryIntentResolver.resolve(new FashionProductSearch(
                    query, category, null, null, null, null, null, null, 5), FashionSearchScope.PUBLIC_REFERENCE);
            var serving = servingSearch.searchGarmentsWithDiagnostics(query, resolved.criteria(), 5);
            var shadow = shadowSearch.searchGarmentsWithDiagnostics(query, resolved.criteria(), 5);
            assertThat(serving.semanticAvailable()).as("serving %s", query).isTrue();
            assertThat(shadow.semanticAvailable()).as("shadow %s", query).isTrue();
            List<String> servingKeys = keys(serving.hardMatches());
            List<String> shadowKeys = keys(shadow.hardMatches());
            double overlap = overlap(servingKeys, shadowKeys);
            if (first(servingKeys).equals(first(shadowKeys)) && overlap >= 0.4d) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("query", query);
            row.put("category", category);
            row.put("servingTop5", exportMatches(output, query, "serving", serving.hardMatches(), exported));
            row.put("shadowTop5", exportMatches(output, query, "shadow", shadow.hardMatches(), exported));
            row.put("top1Changed", !first(servingKeys).equals(first(shadowKeys)));
            row.put("top5Overlap", overlap);
            changedRows.add(row);
        }

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("version", "fashion-rag-v1.1-phase19-fabric-delta-audit-v1");
        report.put("generatedAt", Instant.now().toString());
        report.put("shadowCollection", shadowName);
        report.put("changedQueryCount", changedRows.size());
        report.put("exportedImageCount", exported.size());
        report.put("trafficSwitched", false);
        report.put("rows", changedRows);
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(
                output.resolve("fabric-delta-audit-report.json").toFile(), report);
        assertThat(changedRows).isNotEmpty();
    }

    private List<Map<String, Object>> exportMatches(Path output, String query, String side,
            List<SemanticReferenceGarmentMatch> matches, Set<String> exported) throws Exception {
        List<Map<String, Object>> result = new ArrayList<>();
        int rank = 0;
        for (SemanticReferenceGarmentMatch match : matches) {
            rank++;
            FashionReferenceGarment garment = match.garment();
            String key = match.look().id() + ":" + garment.itemIndex();
            String safeQuery = query.replaceAll("[^a-zA-Z0-9\\u4e00-\\u9fff]+", "_");
            String file = safeQuery + "_" + side + "_rank_" + rank + ".png";
            byte[] image = referenceService.garmentImage(garment.cutoutAssetId(), garment.cutoutAssetVersion())
                    .orElseThrow(() -> new IllegalStateException("missing cutout " + key));
            Files.write(output.resolve("images").resolve(file), image);
            exported.add(file);
            result.add(Map.of("rank", rank, "key", key, "displayName", garment.displayName(),
                    "categoryCode", garment.categoryCode(), "thicknessCode", garment.thicknessCode(),
                    "breathabilityCode", garment.breathabilityCode(), "imageFile", "images/" + file,
                    "imageSha256", garment.cutoutSha256()));
        }
        return result;
    }

    private static List<String> keys(List<SemanticReferenceGarmentMatch> matches) {
        return matches.stream().map(match -> match.look().id() + ":" + match.garment().itemIndex()).toList();
    }
    private static String first(List<String> values) { return values.isEmpty() ? "" : values.getFirst(); }
    private static double overlap(List<String> left, List<String> right) {
        Set<String> union = new LinkedHashSet<>(left);
        union.addAll(right);
        if (union.isEmpty()) return 1d;
        Set<String> intersection = new LinkedHashSet<>(left);
        intersection.retainAll(right);
        return (double) intersection.size() / union.size();
    }
}
