package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.fashion.persistence.FashionHistoryRepository;
import com.example.ykdsummer.fashion.persistence.FashionHistoryRepository.Entry;
import com.example.ykdsummer.fashion.persistence.FashionHistoryRepository.Kind;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class FashionHistorySearchServiceTest {
    @Test
    void ranksMatchingSuccessfulHistoryAcrossBothPersistenceSources() {
        FashionHistoryRepository repository = org.mockito.Mockito.mock(FashionHistoryRepository.class);
        Entry unrelatedRecent = new Entry(Kind.MULTI_IMAGE_EDIT, Instant.parse("2026-09-23T10:00:00Z"),
                "把白色衬衫换到模特身上", "img_aaaaaaaaaaaa", 2);
        Entry matchingWardrobeTryOn = new Entry(Kind.WARDROBE_TRY_ON, Instant.parse("2026-09-20T10:00:00Z"),
                "黑色宽松长裤", "img_bbbbbbbbbbbb", 1);
        when(repository.successfulMultiImageEdits("user", null, null, 300))
                .thenReturn(List.of(unrelatedRecent));
        when(repository.successfulWardrobeTryOns("user", null, null, 300))
                .thenReturn(List.of(matchingWardrobeTryOn));

        List<FashionHistorySearchService.Match> result =
                new FashionHistorySearchService(repository).search("user", "黑色裤子", null, null, 3);

        assertThat(result).extracting(match -> match.entry().resultAssetId())
                .containsExactly("img_bbbbbbbbbbbb");
    }

    @Test
    void blankQueryReturnsOnlyTheMostRecentBoundedCandidates() {
        FashionHistoryRepository repository = org.mockito.Mockito.mock(FashionHistoryRepository.class);
        Entry newer = new Entry(Kind.MULTI_IMAGE_EDIT, Instant.parse("2026-09-23T10:00:00Z"),
                "蓝色上衣", "img_aaaaaaaaaaaa", 2);
        Entry older = new Entry(Kind.WARDROBE_TRY_ON, Instant.parse("2026-09-20T10:00:00Z"),
                "黑色裤子", "img_bbbbbbbbbbbb", 1);
        when(repository.successfulMultiImageEdits("user", null, null, 300)).thenReturn(List.of(newer));
        when(repository.successfulWardrobeTryOns("user", null, null, 300)).thenReturn(List.of(older));

        List<FashionHistorySearchService.Match> result =
                new FashionHistorySearchService(repository).search("user", "", null, null, 1);

        assertThat(result).extracting(match -> match.entry().resultAssetId())
                .containsExactly("img_aaaaaaaaaaaa");
    }
}
