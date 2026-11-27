package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.config.FashionSemanticProperties;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.domain.FashionQueryIntentResolver;
import com.example.ykdsummer.fashion.domain.FashionReferenceGarment;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import com.example.ykdsummer.fashion.domain.SemanticReferenceGarmentMatch;
import com.example.ykdsummer.fashion.persistence.FashionReferenceRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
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

/** Read-only Phase 12 audit for paired deltas and the DATASET-203 correction. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.phase12.audit.live", matches = "true")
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
class FashionSemanticPhase12TargetedAuditLiveProbeTest {
    private static final String DEFAULT_SHADOW = "ykd_fashion_wardrobe_v11_shadow_20260805_r3";
    private static final Path DEFAULT_OUTPUT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase12-targeted-audit-r3");
    private static final List<AuditQuery> AUDIT_QUERIES = List.of(
            new AuditQuery(14, "浅灰宽松休闲长裤", "BOTTOM"),
            new AuditQuery(17, "浅蓝宽松牛仔裤", "BOTTOM"),
            new AuditQuery(23, "黑色宽松工装短裤", "BOTTOM"),
            new AuditQuery(37, "帮我找一条深色裤子", "BOTTOM"));
    private static final long DATASET_203_LOOK_ID = 240L;
    private static final int DATASET_203_ITEM_INDEX = 1;

    @Autowired private FashionReferenceSemanticSearchService servingSearch;
    @Autowired private FashionReferenceRepository references;
    @Autowired private FashionReferenceService referenceService;
    @Autowired private FashionSemanticProperties properties;
    @Autowired private io.qdrant.client.QdrantClient qdrant;
    @Autowired @Qualifier("fashionEmbeddingModel") private EmbeddingModel embeddings;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void exportsCurrentDeltaImagesAndVerifiesDataset203() throws Exception {
        String shadowName = System.getProperty("fashion.rag.v11.shadow.collection", DEFAULT_SHADOW).strip();
        Path output = Path.of(System.getProperty("fashion.rag.v11.phase12.audit.output",
                DEFAULT_OUTPUT.toString())).toAbsolutePath().normalize();
        assertThat(qdrant.collectionExistsAsync(shadowName).get()).isTrue();

        VectorStore shadowStore = QdrantVectorStore.builder(qdrant, embeddings)
                .collectionName(shadowName)
                .initializeSchema(false)
                .build();
        FashionReferenceSemanticSearchService shadowSearch =
                new FashionReferenceSemanticSearchService(references, shadowStore, properties);
        Files.createDirectories(output.resolve("images"));

        List<Map<String, Object>> queryRows = new ArrayList<>();
        Set<String> exported = new LinkedHashSet<>();
        for (AuditQuery audit : AUDIT_QUERIES) {
            var resolved = FashionQueryIntentResolver.resolve(
                    new FashionProductSearch(audit.query(), audit.category(), null, null, null, null, null,
                            null, null, 5), FashionSearchScope.PUBLIC_REFERENCE);
            var serving = servingSearch.searchGarmentsWithDiagnostics(audit.query(), resolved.criteria(), 5);
            var shadow = shadowSearch.searchGarmentsWithDiagnostics(audit.query(), resolved.criteria(), 5);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("caseNo", audit.caseNo());
            row.put("query", audit.query());
            row.put("criteria", resolved.criteria().summary());
            row.put("serving", exportMatches(output, audit.caseNo(), "serving", serving.hardMatches(), exported));
            row.put("shadow", exportMatches(output, audit.caseNo(), "shadow", shadow.hardMatches(), exported));
            row.put("servingSemanticAvailable", serving.semanticAvailable());
            row.put("shadowSemanticAvailable", shadow.semanticAvailable());
            queryRows.add(row);
            assertThat(serving.semanticAvailable()).as("serving %s", audit.query()).isTrue();
            assertThat(shadow.semanticAvailable()).as("shadow %s", audit.query()).isTrue();
        }

        FashionReferenceGarment corrected = references.findActiveByIds(List.of(DATASET_203_LOOK_ID)).stream()
                .flatMap(look -> look.garments().stream())
                .filter(garment -> garment.itemIndex() == DATASET_203_ITEM_INDEX)
                .findFirst().orElseThrow();
        assertThat(corrected.displayName()).isEqualTo("深蓝色格纹拼接Polo衫");
        assertThat(corrected.colorPrimary()).isEqualTo("DARK_BLUE");
        assertThat(corrected.patternCode()).isEqualTo("CHECKED");

        List<Map<String, Object>> correctionRows = new ArrayList<>();
        correctionRows.add(targetedCorrectionRow(shadowSearch, "白色格纹Polo上衣", false));
        correctionRows.add(targetedCorrectionRow(shadowSearch, "深蓝色格纹拼接Polo衫", true));

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("version", "phase12-targeted-audit-r3");
        report.put("shadowCollection", shadowName);
        report.put("trafficSwitched", false);
        report.put("pairedDeltaQueryCount", AUDIT_QUERIES.size());
        report.put("queries", queryRows);
        report.put("dataset203", correctionRows);
        Files.writeString(output.resolve("targeted-audit-report-r3.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));
        Files.writeString(output.resolve("manifest.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of(
                        "version", "phase12-targeted-audit-r3",
                        "queryCount", AUDIT_QUERIES.size(),
                        "imageCount", exported.size(),
                        "scope", "PUBLIC_REFERENCE / clean cutouts; read-only export",
                        "manualLabels", "PENDING")));
    }

    private List<Map<String, Object>> exportMatches(Path output, int caseNo, String side,
            List<SemanticReferenceGarmentMatch> matches, Set<String> exported) throws Exception {
        List<Map<String, Object>> rows = new ArrayList<>();
        int rank = 0;
        for (SemanticReferenceGarmentMatch match : matches) {
            rank++;
            FashionReferenceLook look = match.look();
            FashionReferenceGarment garment = match.garment();
            String key = look.id() + ":" + garment.itemIndex();
            String fileName = String.format("case_%02d_%s_rank_%d.png", caseNo, side, rank);
            byte[] image = referenceService.garmentImage(garment.cutoutAssetId(), garment.cutoutAssetVersion())
                    .orElseThrow(() -> new IllegalStateException("missing cutout for " + key));
            Files.write(output.resolve("images").resolve(fileName), image);
            exported.add(fileName);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("rank", rank);
            row.put("key", key);
            row.put("lookId", look.id());
            row.put("itemIndex", garment.itemIndex());
            row.put("displayName", garment.displayName());
            row.put("categoryCode", garment.categoryCode());
            row.put("subCategoryCode", garment.subCategoryCode());
            row.put("colorPrimary", garment.colorPrimary());
            row.put("patternCode", garment.patternCode());
            row.put("imageSha256", garment.cutoutSha256());
            row.put("imageFile", "images/" + fileName);
            rows.add(row);
        }
        return rows;
    }

    private Map<String, Object> targetedCorrectionRow(FashionReferenceSemanticSearchService shadowSearch,
            String query, boolean shouldContainCorrected) {
        var resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch(query, "TOP", null, null, null, null, null,
                        null, null, 10), FashionSearchScope.PUBLIC_REFERENCE);
        var result = shadowSearch.searchGarmentsWithDiagnostics(query, resolved.criteria(), 10);
        String key = DATASET_203_LOOK_ID + ":" + DATASET_203_ITEM_INDEX;
        boolean contains = result.hardMatches().stream()
                .anyMatch(match -> match.look().id() == DATASET_203_LOOK_ID
                        && match.garment().itemIndex() == DATASET_203_ITEM_INDEX);
        assertThat(contains).as("DATASET-203 membership for %s", query).isEqualTo(shouldContainCorrected);
        return Map.of("query", query, "criteria", resolved.criteria().summary(),
                "semanticAvailable", result.semanticAvailable(), "vectorHits", result.vectorHits(),
                "hardMatchKeys", result.hardMatches().stream()
                        .map(match -> match.look().id() + ":" + match.garment().itemIndex()).toList(),
                "dataset203Key", key, "containsDataset203", contains,
                "expectedContainsDataset203", shouldContainCorrected);
    }

    private record AuditQuery(int caseNo, String query, String category) { }
}
