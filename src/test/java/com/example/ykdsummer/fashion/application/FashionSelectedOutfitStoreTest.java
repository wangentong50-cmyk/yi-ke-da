package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.domain.OutfitRecommendationResult;
import com.example.ykdsummer.fashion.domain.OutfitRenderStatus;
import com.example.ykdsummer.fashion.persistence.OutfitRecommendationRepository;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FashionSelectedOutfitStoreTest {

    @Test
    void pinsSourcesAndImageVersionsThenLocksASelectedRank() {
        FashionSelectedOutfitStore store = new FashionSelectedOutfitStore();
        FashionSelectedOutfitStore.Option first = option(1, "PERSONAL_WARDROBE", "EXTERNAL_CANDIDATE");
        FashionSelectedOutfitStore.Option second = option(2, "EXTERNAL_CANDIDATE", "PERSONAL_WARDROBE");

        store.open("wechat-user", "recommendation-1", "CROSS_SOURCE", List.of(first, second));

        assertThat(store.selected("wechat-user")).isEmpty();
        assertThat(store.select("wechat-user", 2)).isPresent();
        assertThat(store.selected("wechat-user")).get()
                .extracting(FashionSelectedOutfitStore.Option::rank)
                .isEqualTo(2);
        assertThat(store.selected("wechat-user").orElseThrow().garments())
                .extracting(FashionSelectedOutfitStore.Garment::assetVersion)
                .containsExactly(1, 2);
        assertThat(store.contextFor("wechat-user"))
                .contains("模式=CROSS_SOURCE", "当前选择=第2套",
                        "PERSONAL_WARDROBE", "EXTERNAL_CANDIDATE");
    }

    @Test
    void changingSelectionClearsThePreviousTryOnTask() {
        FashionSelectedOutfitStore store = new FashionSelectedOutfitStore();
        store.open("wechat-user", "recommendation-1", "CROSS_SOURCE", List.of(
                option(1, "PERSONAL_WARDROBE", "EXTERNAL_CANDIDATE"),
                option(2, "EXTERNAL_CANDIDATE", "PERSONAL_WARDROBE")));
        store.select("wechat-user", 1);
        store.markTryOnTask("wechat-user", "tryon-1");

        store.select("wechat-user", 2);

        assertThat(store.current("wechat-user")).get().satisfies(current -> {
            assertThat(current.selectedRank()).isEqualTo(2);
            assertThat(current.tryOnTaskId()).isBlank();
        });
    }

    @Test
    void boardReadinessIsBoundToTheExactRenderedOutfitAndResetForANewRecommendation() {
        FashionSelectedOutfitStore store = new FashionSelectedOutfitStore();
        FashionSelectedOutfitStore.Option first = option(1, "PERSONAL_WARDROBE", "EXTERNAL_CANDIDATE");
        FashionSelectedOutfitStore.Option second = option(2, "EXTERNAL_CANDIDATE", "PERSONAL_WARDROBE");
        store.open("guest", "rec-1", "CROSS_SOURCE", List.of(first, second));

        store.markBoardsComposed("guest", List.of(first));
        assertThat(store.boardReadyForCurrentSelection("guest")).isFalse();
        store.select("guest", 1);
        assertThat(store.boardReadyForCurrentSelection("guest")).isTrue();
        store.select("guest", 2);
        assertThat(store.boardReadyForCurrentSelection("guest")).isFalse();

        store.open("guest", "rec-2", "CROSS_SOURCE", List.of(first));
        assertThat(store.boardReadyForCurrentSelection("guest")).isFalse();
    }

    @Test
    void exposesStableKeysForReplacementExclusions() {
        FashionSelectedOutfitStore store = new FashionSelectedOutfitStore();
        store.open("wechat-user", "recommendation-1", "PERSONAL_WARDROBE", List.of(
                option(1, "PERSONAL_WARDROBE", "PERSONAL_WARDROBE")));

        assertThat(store.currentPersonalOutfitKeys("wechat-user"))
                .containsExactly("BOTTOM=12|TOP=11");
        assertThat(store.currentOptionIdentityKeys("wechat-user"))
                .containsExactly("PERSONAL_WARDROBE:BOTTOM:12|PERSONAL_WARDROBE:TOP:11");
    }

    @Test
    void staleTryOnTaskRemainsKnownButIsNoLongerCurrentAfterChangingSelection() {
        FashionSelectedOutfitStore store = new FashionSelectedOutfitStore();
        store.open("wechat-user", "recommendation-1", "CROSS_SOURCE", List.of(
                option(1, "PERSONAL_WARDROBE", "EXTERNAL_CANDIDATE"),
                option(2, "EXTERNAL_CANDIDATE", "PERSONAL_WARDROBE")));
        store.select("wechat-user", 1);

        assertThat(store.markTryOnTask("wechat-user", "recommendation-1", "tryon-old")).isTrue();
        store.select("wechat-user", 2);

        assertThat(store.isKnownTryOnTask("wechat-user", "tryon-old")).isTrue();
        assertThat(store.isCurrentTryOnTask("wechat-user", "tryon-old")).isFalse();
    }

    @Test
    void replacingOneSlotPreservesTheOtherGarmentAndInvalidatesTheOldTask() {
        FashionSelectedOutfitStore store = new FashionSelectedOutfitStore();
        store.open("wechat-user", "recommendation-1", "PERSONAL_WARDROBE",
                List.of(optionWithIds(1, 11, 12)));
        store.select("wechat-user", 1);
        store.markTryOnTask("wechat-user", "tryon-old");

        FashionSelectedOutfitStore.Garment replacement = new FashionSelectedOutfitStore.Garment(
                "PERSONAL_WARDROBE", 21, "", "白色衬衫", "TOP", "SHIRT", "WHITE",
                "wechat-user", "top-new", 2);
        assertThat(store.replaceSelectedGarment("wechat-user", "TOP", replacement)).get()
                .satisfies(result -> {
                    assertThat(result.previous().wardrobeItemId()).isEqualTo(11);
                    assertThat(result.option().garments())
                            .extracting(FashionSelectedOutfitStore.Garment::wardrobeItemId)
                            .containsExactly(21L, 12L);
                });
        assertThat(store.current("wechat-user")).get().satisfies(current -> {
            assertThat(current.tryOnTaskId()).isBlank();
            assertThat(current.generation()).isEqualTo(2);
        });
    }

    @Test
    void copiesATopFromAnotherOptionIntoTheTargetWithoutCreatingATryOnTask() {
        FashionSelectedOutfitStore store = new FashionSelectedOutfitStore();
        store.open("wechat-user", "recommendation-1", "PERSONAL_WARDROBE", List.of(
                optionWithIds(1, 11, 12), optionWithIds(2, 21, 22)));

        assertThat(store.replaceOptionGarmentFromOption("wechat-user", 1, 2, "上衣")).get()
                .satisfies(result -> {
                    assertThat(result.previous().wardrobeItemId()).isEqualTo(11);
                    assertThat(result.replacement().wardrobeItemId()).isEqualTo(21);
                    assertThat(result.option().garments())
                            .extracting(FashionSelectedOutfitStore.Garment::wardrobeItemId)
                            .containsExactly(21L, 12L);
                });
        assertThat(store.current("wechat-user")).get().satisfies(current -> {
            assertThat(current.selectedRank()).isEqualTo(1);
            assertThat(current.tryOnTaskId()).isBlank();
        });
    }

    @Test
    void accumulatesShownIdentitiesAcrossReplacementRounds() {
        FashionSelectedOutfitStore store = new FashionSelectedOutfitStore();
        store.open("wechat-user", "recommendation-1", "PERSONAL_WARDROBE", List.of(
                option(1, "PERSONAL_WARDROBE", "PERSONAL_WARDROBE")));
        FashionSelectedOutfitStore.Option second = new FashionSelectedOutfitStore.Option(1, List.of(
                new FashionSelectedOutfitStore.Garment(
                        "PERSONAL_WARDROBE", 21, "", "蓝色上衣", "TOP", "TOP",
                        "BLUE", "user", "top-2", 1),
                new FashionSelectedOutfitStore.Garment(
                        "PERSONAL_WARDROBE", 22, "", "灰色裤子", "BOTTOM", "BOTTOM",
                        "GRAY", "user", "bottom-2", 1)
        ), "第二套", "SEMANTIC_VECTOR", List.of());
        store.open("wechat-user", "recommendation-2", "PERSONAL_WARDROBE", List.of(second));

        assertThat(store.currentPersonalOutfitKeys("wechat-user"))
                .containsExactlyInAnyOrder("BOTTOM=12|TOP=11", "BOTTOM=22|TOP=21");
        assertThat(store.currentOptionCount("wechat-user")).isEqualTo(1);
    }

    @Test
    void keepsTenOptionsAndAllowsTheTenthToBeSelected() {
        FashionSelectedOutfitStore store = new FashionSelectedOutfitStore();
        List<FashionSelectedOutfitStore.Option> options = java.util.stream.IntStream.rangeClosed(1, 10)
                .mapToObj(rank -> optionWithIds(rank, rank * 2L - 1, rank * 2L))
                .toList();

        store.open("wechat-user", "recommendation-10", "PERSONAL_WARDROBE", options);

        assertThat(store.current("wechat-user")).get().satisfies(current -> {
            assertThat(current.options()).hasSize(10);
            assertThat(current.options()).extracting(FashionSelectedOutfitStore.Option::rank)
                    .containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
        });
        assertThat(store.select("wechat-user", 10)).isPresent();
        assertThat(store.selected("wechat-user")).get()
                .extracting(FashionSelectedOutfitStore.Option::rank).isEqualTo(10);
        assertThat(store.currentPersonalOutfitKeys("wechat-user")).hasSize(10);
    }

    @Test
    void restoresDurablePersonalGarmentsWithTheConversationOwnerAsAssetOwner() {
        FashionSelectedOutfitStore store = new FashionSelectedOutfitStore();
        OutfitRecommendationRepository durable = mock(OutfitRecommendationRepository.class);
        when(durable.latest("wechat-user")).thenReturn(Optional.of(new OutfitRecommendationResult(
                "recommendation-after-restart", 20L,
                List.of(new OutfitRecommendationResult.Option(
                        "option-1", 1,
                        List.of(
                                new OutfitRecommendationResult.Item(20L, "TOP", "灰色宽松T恤", "T_SHIRT", "GRAY",
                                        191L, "img_9bfe6bacbee8", 1),
                                new OutfitRecommendationResult.Item(42L, "BOTTOM", "深灰宽松阔腿裤", "STRAIGHT_PANTS", "GRAY",
                                        255L, "img_72606e60caee", 1)),
                        88d, Map.of(), List.of(), "灰色宽松T恤 + 深灰宽松阔腿裤",
                        OutfitRenderStatus.SUBMITTED, "", 0, "")),
                null, null)));
        store.setDurableRecommendations(durable);

        assertThat(store.select("wechat-user", 1)).isPresent();
        assertThat(store.selected("wechat-user")).get().satisfies(option -> {
            assertThat(option.garments()).extracting(FashionSelectedOutfitStore.Garment::assetOwner)
                    .containsExactly("wechat-user", "wechat-user");
            assertThat(option.garments()).extracting(FashionSelectedOutfitStore.Garment::assetId)
                    .containsExactly("img_9bfe6bacbee8", "img_72606e60caee");
        });
    }

    @Test
    void restoresTheSelectedRankFromDurableRecommendationActionAfterRestart() {
        FashionSelectedOutfitStore store = new FashionSelectedOutfitStore();
        FashionRecommendationActionStore actions = new FashionRecommendationActionStore();
        OutfitRecommendationResult result = recommendationWithTwoOptions();
        actions.open("wechat-user", result);
        assertThat(actions.select("wechat-user", 2)).isPresent();
        store.setRecommendationActions(actions);

        OutfitRecommendationRepository durable = mock(OutfitRecommendationRepository.class);
        when(durable.latest("wechat-user")).thenReturn(Optional.of(result));
        store.setDurableRecommendations(durable);

        assertThat(store.selected("wechat-user")).get()
                .extracting(FashionSelectedOutfitStore.Option::rank).isEqualTo(2);
    }

    @Test
    void synchronizesExplicitSelectionWithDurableRecommendationAction() {
        FashionSelectedOutfitStore store = new FashionSelectedOutfitStore();
        FashionRecommendationActionStore actions = new FashionRecommendationActionStore();
        OutfitRecommendationResult result = recommendationWithTwoOptions();
        actions.open("wechat-user", result);
        store.setRecommendationActions(actions);
        store.open("wechat-user", result.recommendationId(), "PERSONAL_WARDROBE",
                List.of(optionWithIds(1, 11, 12), optionWithIds(2, 21, 22)));

        assertThat(store.select("wechat-user", 2)).isPresent();
        assertThat(actions.snapshot("wechat-user")).get()
                .extracting(FashionRecommendationActionStore.Snapshot::selectedRank).isEqualTo(2);
    }

    private static OutfitRecommendationResult recommendationWithTwoOptions() {
        return new OutfitRecommendationResult(
                "recommendation-after-restart", 20L,
                List.of(
                        new OutfitRecommendationResult.Option("option-1", 1,
                                List.of(new OutfitRecommendationResult.Item(11L, "TOP", "上衣1", "TOP", "GRAY", 1L, "img-top-1", 1),
                                        new OutfitRecommendationResult.Item(12L, "BOTTOM", "下装1", "BOTTOM", "BLACK", 2L, "img-bottom-1", 1)),
                                88d, Map.of(), List.of(), "方案1", OutfitRenderStatus.SUBMITTED, "", 0, ""),
                        new OutfitRecommendationResult.Option("option-2", 2,
                                List.of(new OutfitRecommendationResult.Item(21L, "TOP", "上衣2", "TOP", "BLUE", 1L, "img-top-2", 1),
                                        new OutfitRecommendationResult.Item(22L, "BOTTOM", "下装2", "BOTTOM", "GRAY", 2L, "img-bottom-2", 1)),
                                87d, Map.of(), List.of(), "方案2", OutfitRenderStatus.SUBMITTED, "", 0, "")),
                null, null);
    }

    private static FashionSelectedOutfitStore.Option option(int rank, String firstScope, String secondScope) {
        return new FashionSelectedOutfitStore.Option(rank, List.of(
                new FashionSelectedOutfitStore.Garment(
                        firstScope, 11, "candidate-top", "灰色短袖", "TOP",
                        "T_SHIRT", "GRAY", "owner-a", "asset-a", 1),
                new FashionSelectedOutfitStore.Garment(
                        secondScope, 12, "candidate-bottom", "黑色直筒裤", "BOTTOM",
                        "STRAIGHT_PANTS", "BLACK", "owner-b", "asset-b", 2)
        ), "灰色短袖 + 黑色直筒裤", "SEMANTIC_VECTOR", List.of("向量召回"));
    }

    private static FashionSelectedOutfitStore.Option optionWithIds(int rank, long topId, long bottomId) {
        return new FashionSelectedOutfitStore.Option(rank, List.of(
                new FashionSelectedOutfitStore.Garment(
                        "PERSONAL_WARDROBE", topId, "", "上衣" + rank, "TOP", "TOP",
                        "GRAY", "wechat-user", "top-" + rank, 1),
                new FashionSelectedOutfitStore.Garment(
                        "PERSONAL_WARDROBE", bottomId, "", "下装" + rank, "BOTTOM", "BOTTOM",
                        "BLACK", "wechat-user", "bottom-" + rank, 1)
        ), "方案" + rank, "SEMANTIC_VECTOR", List.of());
    }
}
