package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.fashion.domain.FashionReferenceGarment;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;
import com.example.ykdsummer.fashion.persistence.FashionReferenceRepository;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FashionReferenceServiceTest {
    @Test void directLookupChecksActiveStatusWithoutUsingRecentSnapshot() {
        var repository=mock(FashionReferenceRepository.class);var service=new FashionReferenceService(repository,mock(LocalImageAssetStore.class));
        var old=mock(FashionReferenceLook.class);when(old.status()).thenReturn("ACTIVE");
        when(repository.findByReferenceCode("old")).thenReturn(java.util.Optional.of(old));when(repository.findById(9001)).thenReturn(java.util.Optional.of(old));
        assertThat(service.activeByReferenceCode("old")).contains(old);assertThat(service.activeById(9001)).contains(old);
        when(old.status()).thenReturn("INACTIVE");assertThat(service.activeByReferenceCode("old")).isEmpty();assertThat(service.activeById(9001)).isEmpty();
        org.mockito.Mockito.verify(repository,org.mockito.Mockito.never()).activeLooks(org.mockito.ArgumentMatchers.anyInt());
    }
    @Test
    void reusesActiveLookSnapshotForRepeatedFilteredQueries() {
        FashionReferenceRepository repository = mock(FashionReferenceRepository.class);
        LocalImageAssetStore images = mock(LocalImageAssetStore.class);
        FashionReferenceLook look = mock(FashionReferenceLook.class);
        when(look.garments()).thenReturn(List.of());
        when(repository.activeLooks(2000)).thenReturn(List.of(look));

        FashionReferenceService service = new FashionReferenceService(repository, images);
        WardrobeSearchCriteria criteria = WardrobeSearchCriteria.from(
                "PANTS", null, List.of(), null, null, List.of(), List.of(), null);

        assertThat(service.search(criteria, 5)).isEmpty();
        assertThat(service.search(criteria, 5)).isEmpty();

        verify(repository).activeLooks(2000);
    }

    @Test
    void allowsCandidateFallbackToScanTheFullActiveSnapshot() {
        FashionReferenceRepository repository = mock(FashionReferenceRepository.class);
        LocalImageAssetStore images = mock(LocalImageAssetStore.class);
        FashionReferenceLook matching = mock(FashionReferenceLook.class);
        FashionReferenceGarment garment = mock(FashionReferenceGarment.class);
        when(repository.activeLooks(2000)).thenReturn(List.of(matching));
        when(matching.garments()).thenReturn(List.of(garment));
        when(garment.categoryCode()).thenReturn("BOTTOM");
        when(garment.subCategoryCode()).thenReturn("CASUAL_PANTS");
        when(garment.silhouetteCode()).thenReturn("STRAIGHT");
        when(garment.lengthCode()).thenReturn("FULL_LENGTH");
        when(garment.colorPrimary()).thenReturn("BLACK");
        when(garment.secondaryColors()).thenReturn(List.of());
        when(garment.styleTags()).thenReturn(List.of());
        when(garment.fitCode()).thenReturn("RELAXED");
        when(garment.patternCode()).thenReturn("SOLID");
        when(garment.seasonTags()).thenReturn(List.of());
        when(garment.occasionTags()).thenReturn(List.of());
        when(garment.materialTags()).thenReturn(List.of("COTTON"));

        FashionReferenceService service = new FashionReferenceService(repository, images);
        WardrobeSearchCriteria criteria = new WardrobeSearchCriteria(
                Set.of("CASUAL_PANTS"), "BLACK", Set.of(), "", "", Set.of(), Set.of(),
                "STRAIGHT", "FULL_LENGTH", "", Set.of(), Set.of(), Set.of());

        assertThat(service.search(criteria, 2000)).containsExactly(matching);
        verify(repository).activeLooks(2000);
    }
}
