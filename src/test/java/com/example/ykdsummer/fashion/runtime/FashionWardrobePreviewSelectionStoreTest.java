package com.example.ykdsummer.fashion.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.domain.WardrobeItem;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class FashionWardrobePreviewSelectionStoreTest {

    @Test
    void resolvesPageAndPositionForOnlyTheCurrentUsersLatestPreview() {
        FashionWardrobePreviewSelectionStore store = new FashionWardrobePreviewSelectionStore();
        store.replace("user-a", List.of(item(11), item(12), item(13), item(14), item(15)));

        assertThat(store.select("user-a", 1, "右下")).map(value -> value.wardrobeItemId()).contains(14L);
        assertThat(store.select("user-a", 2, "左上")).map(value -> value.wardrobeItemId()).contains(15L);
        assertThat(store.select("user-b", 1, "左上")).isEmpty();
        assertThat(store.select("user-a", 2, "右上")).isEmpty();
    }

    @Test
    void advancesToDifferentItemsWithoutLosingTheCurrentPositionMap() {
        FashionWardrobePreviewSelectionStore store = new FashionWardrobePreviewSelectionStore();
        store.replace("user-a", List.of(item(11), item(12)));

        store.advance("user-a", List.of(item(21), item(22)));

        assertThat(store.hasActiveSession("user-a")).isTrue();
        assertThat(store.seenItemIds("user-a")).containsExactlyInAnyOrder(11L, 12L, 21L, 22L);
        assertThat(store.select("user-a", 1, "左上"))
                .map(FashionWardrobePreviewSelectionStore.Selection::wardrobeItemId)
                .contains(21L);
    }

    @Test
    void restoresTheQuotedContactSheetPageAndEveryVisibleSlotByExactBytes() {
        FashionWardrobePreviewSelectionStore store = new FashionWardrobePreviewSelectionStore();
        byte[] pageBytes = {9, 8, 7, 6};
        store.replace("user-a", List.of(item(11), item(12), item(13), item(14), item(15)));

        store.recordPageArtifact("user-a", 1, pageBytes);

        assertThat(store.resolvePageArtifact("user-a", pageBytes)).get().satisfies(page -> {
            assertThat(page.pageNumber()).isEqualTo(1);
            assertThat(page.slots()).containsEntry("左上", 11L)
                    .containsEntry("右上", 12L)
                    .containsEntry("左下", 13L)
                    .containsEntry("右下", 14L);
        });
        assertThat(store.resolvePageArtifact("user-b", pageBytes)).isEmpty();
        assertThat(store.resolvePageArtifact("user-a", new byte[]{1, 2, 3})).isEmpty();
    }

    @Test
    void quotedPageOverridesTheLatestPreviewWithoutRequiringItsPageNumber() {
        FashionWardrobePreviewSelectionStore store = new FashionWardrobePreviewSelectionStore();
        byte[] olderPage = {9, 8, 7, 6};
        store.replace("user-a", List.of(item(11), item(12), item(13), item(14)));
        store.recordPageArtifact("user-a", 1, olderPage);
        FashionWardrobePreviewSelectionStore.PageArtifact quoted =
                store.resolvePageArtifact("user-a", olderPage).orElseThrow();

        store.replace("user-a", List.of(item(21), item(22), item(23), item(24)));
        store.activateQuotedPage("user-a", quoted);

        assertThat(store.select("user-a", 99, "左上"))
                .get()
                .satisfies(selection -> {
                    assertThat(selection.pageNumber()).isEqualTo(1);
                    assertThat(selection.wardrobeItemId()).isEqualTo(11L);
                });
        assertThat(store.select("user-a", 1, "左上"))
                .map(FashionWardrobePreviewSelectionStore.Selection::wardrobeItemId)
                .contains(21L);
    }

    private static WardrobeItem item(long id) {
        return new WardrobeItem(id, 1L, "", "T_SHIRT", "WHITE", List.of(), List.of(), "", "", List.of(),
                List.of(), "", "ACTIVE", "SUCCEEDED", 1, null, "USER_CONFIRMED", "", Instant.now(), Instant.now());
    }
}
