package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.config.FashionSemanticProperties;
import com.example.ykdsummer.fashion.application.FashionSemanticShadowIndexService.ShadowBuildReport;
import com.example.ykdsummer.fashion.persistence.FashionCoreRepository;
import com.example.ykdsummer.fashion.persistence.FashionReferenceRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.qdrant.client.QdrantClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Explicit shadow build probe. It never switches aliases or deletes collections. */
@EnabledIfSystemProperty(named = "fashion.rag.v11.shadow.build.live", matches = "true")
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
class FashionSemanticShadowIndexLiveProbeTest {
    private static final String DEFAULT_SHADOW = "ykd_fashion_wardrobe_v11_shadow_20260805_r2";
    private static final Path DEFAULT_REPORT = Path.of(
            "outputs/fashion-rag-v1.1-20260805/phase11-shadow-index/shadow-build-report.json");

    @Autowired private FashionSemanticShadowIndexService shadows;
    @Autowired private FashionSemanticProperties properties;
    @Autowired private FashionCoreRepository wardrobe;
    @Autowired private FashionReferenceRepository references;
    @MockitoBean private com.example.ykdsummer.fashion.runtime.FashionReferenceIndexDispatcher referenceDispatcher;
    @MockitoBean private com.example.ykdsummer.fashion.runtime.FashionSemanticIndexDispatcher wardrobeDispatcher;
    @Autowired private QdrantClient qdrant;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void buildsCompleteReplacementCandidateWithoutMutatingServingCollection() throws Exception {
        String shadowName = System.getProperty("fashion.rag.v11.shadow.collection", DEFAULT_SHADOW).strip();
        Path reportPath = Path.of(System.getProperty("fashion.rag.v11.shadow.report",
                DEFAULT_REPORT.toString())).toAbsolutePath().normalize();
        String servingName = properties.getCollectionName();
        assertThat(shadowName).isNotEqualTo(servingName);
        long servingBefore = count(servingName);
        assertThat(servingBefore).isPositive();

        ShadowBuildReport report = shadows.build(shadowName, 50);

        long servingAfter = count(servingName);
        var source = references.activeLooks(2000);
        int expectedLooks = source.size();
        int expectedGarments = source.stream().mapToInt(look -> look.garments().size()).sum();
        assertThat(report.referenceLookCount()).isEqualTo(expectedLooks);
        assertThat(report.referenceGarmentCount()).isEqualTo(expectedGarments);
        int expectedWardrobeItems = wardrobe.activeWardrobeItemsForIndex(10000).size();
        int expectedPointCount = expectedLooks + expectedGarments + expectedWardrobeItems;
        assertThat(report.wardrobeItemCount()).isEqualTo(expectedWardrobeItems);
        assertThat(report.expectedPointCount()).isEqualTo(expectedPointCount);
        assertThat(report.indexedPointCount()).isEqualTo((long) expectedPointCount);
        assertThat(servingAfter).isEqualTo(servingBefore);
        assertThat(report.documentManifestSha256()).hasSize(64);

        Map<String, Object> output = new LinkedHashMap<>();
        output.put("generatedAt", Instant.now().toString());
        output.put("ready", true);
        output.put("servingCollection", servingName);
        output.put("servingPointCountBefore", servingBefore);
        output.put("servingPointCountAfter", servingAfter);
        output.put("shadow", report);
        output.put("trafficSwitched", false);
        output.put("collectionDeleted", false);
        Files.createDirectories(reportPath.getParent());
        objectMapper.writerWithDefaultPrettyPrinter().writeValue(reportPath.toFile(), output);
    }

    private long count(String collectionName) throws Exception {
        return qdrant.countAsync(collectionName).get(10, TimeUnit.SECONDS);
    }
}
