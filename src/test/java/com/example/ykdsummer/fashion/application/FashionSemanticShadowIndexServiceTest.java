package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.fashion.config.FashionSemanticProperties;
import com.example.ykdsummer.fashion.domain.FashionReferenceGarment;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.example.ykdsummer.fashion.persistence.FashionCoreRepository;
import com.example.ykdsummer.fashion.persistence.FashionReferenceRepository;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;

class FashionSemanticShadowIndexServiceTest {
    private final FashionReferenceRepository references = mock(FashionReferenceRepository.class);
    private final FashionCoreRepository wardrobe = mock(FashionCoreRepository.class);
    private final FashionReferenceVectorDocumentFactory referenceDocuments =
            mock(FashionReferenceVectorDocumentFactory.class);
    private final FashionWardrobeVectorDocumentFactory wardrobeDocuments =
            mock(FashionWardrobeVectorDocumentFactory.class);
    private final FashionShadowVectorStoreFactory stores = mock(FashionShadowVectorStoreFactory.class);
    private final VectorStore vectorStore = mock(VectorStore.class);
    private final FashionSemanticProperties properties = new FashionSemanticProperties();
    private FashionSemanticShadowIndexService service;

    @BeforeEach
    void setUp() {
        properties.setCollectionName("ykd_fashion_wardrobe_v1");
        service = new FashionSemanticShadowIndexService(references, wardrobe, referenceDocuments,
                wardrobeDocuments, stores, properties);
    }

    @Test
    void buildsCompleteShadowInBoundedBatches() {
        FashionReferenceLook look = mock(FashionReferenceLook.class);
        FashionReferenceGarment garment = mock(FashionReferenceGarment.class);
        WardrobeItem item = mock(WardrobeItem.class);
        when(look.garments()).thenReturn(List.of(garment));
        when(references.activeLooks(2000)).thenReturn(List.of(look));
        when(wardrobe.activeWardrobeItemsForIndex(10000)).thenReturn(List.of(item));
        when(referenceDocuments.documents(look)).thenReturn(List.of(
                document("look-1", "look text"),
                document("garment-1", "garment text")));
        when(wardrobeDocuments.document(item)).thenReturn(document("wardrobe-1", "wardrobe text"));
        when(stores.createNew("ykd_shadow_phase11_test")).thenReturn(vectorStore);
        when(stores.count("ykd_shadow_phase11_test")).thenReturn(3L);

        var report = service.build("ykd_shadow_phase11_test", 2);

        assertThat(report.referenceLookCount()).isEqualTo(1);
        assertThat(report.referenceGarmentCount()).isEqualTo(1);
        assertThat(report.wardrobeItemCount()).isEqualTo(1);
        assertThat(report.expectedPointCount()).isEqualTo(3);
        assertThat(report.indexedPointCount()).isEqualTo(3);
        assertThat(report.documentManifestSha256()).hasSize(64);
        verify(vectorStore, times(2)).add(anyList());
    }

    @Test
    void capsEmbeddingBatchesAtProviderLimit() {
        FashionReferenceLook look = mock(FashionReferenceLook.class);
        when(look.garments()).thenReturn(List.of());
        when(references.activeLooks(2000)).thenReturn(List.of(look));
        when(wardrobe.activeWardrobeItemsForIndex(10000)).thenReturn(List.of());
        List<Document> documents = IntStream.range(0, 11)
                .mapToObj(index -> document("document-" + index, "text-" + index))
                .toList();
        when(referenceDocuments.documents(look)).thenReturn(documents);
        when(stores.createNew("ykd_shadow_phase11_batch_cap")).thenReturn(vectorStore);
        when(stores.count("ykd_shadow_phase11_batch_cap")).thenReturn(11L);

        service.build("ykd_shadow_phase11_batch_cap", 50);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Document>> batches = ArgumentCaptor.forClass(List.class);
        verify(vectorStore, times(2)).add(batches.capture());
        assertThat(batches.getAllValues()).extracting(List::size).containsExactly(10, 1);
    }

    @Test
    void refusesServingCollectionAndNonShadowNamesBeforeReadingMysql() {
        assertThatThrownBy(() -> service.build("ykd_fashion_wardrobe_v1", 50))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.build("ykd_fashion_v11_candidate", 50))
                .isInstanceOf(IllegalArgumentException.class);

        verify(references, never()).activeLooks(2000);
        verify(wardrobe, never()).activeWardrobeItemsForIndex(10000);
    }

    @Test
    void refusesDuplicateDocumentIdsBeforeCreatingCollection() {
        FashionReferenceLook look = mock(FashionReferenceLook.class);
        WardrobeItem item = mock(WardrobeItem.class);
        when(look.garments()).thenReturn(List.of());
        when(references.activeLooks(2000)).thenReturn(List.of(look));
        when(wardrobe.activeWardrobeItemsForIndex(10000)).thenReturn(List.of(item));
        when(referenceDocuments.documents(look)).thenReturn(List.of(document("same-id", "look")));
        when(wardrobeDocuments.document(item)).thenReturn(document("same-id", "wardrobe"));

        assertThatThrownBy(() -> service.build("ykd_shadow_phase11_duplicate", 50))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Duplicate shadow document IDs");
        verify(stores, never()).createNew("ykd_shadow_phase11_duplicate");
    }

    @Test
    void failsClosedWhenQdrantCountDoesNotMatchSource() {
        FashionReferenceLook look = mock(FashionReferenceLook.class);
        when(look.garments()).thenReturn(List.of());
        when(references.activeLooks(2000)).thenReturn(List.of(look));
        when(wardrobe.activeWardrobeItemsForIndex(10000)).thenReturn(List.of());
        when(referenceDocuments.documents(look)).thenReturn(List.of(document("look-1", "look")));
        when(stores.createNew("ykd_shadow_phase11_count")).thenReturn(vectorStore);
        when(stores.count("ykd_shadow_phase11_count")).thenReturn(0L);

        assertThatThrownBy(() -> service.build("ykd_shadow_phase11_count", 50))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Shadow point count mismatch");
    }

    private static Document document(String id, String text) {
        return new Document(id, text, Map.of());
    }
}
