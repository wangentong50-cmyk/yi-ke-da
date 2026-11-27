package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.domain.OutfitRecommendationResult;
import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.fashion.domain.OutfitRenderStatus;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FashionRecommendationActionStoreTest {

    @Test
    void compiledRoutePlanControlsOneTurnTryOnConsent() {
        FashionRecommendationActionStore store = new FashionRecommendationActionStore();
        store.open("user-a", recommendation());
        store.select("user-a", 2);

        store.observeRoutePlan("user-a", plan(false));
        assertThat(store.checkTryOn("user-a", 202L).allowed()).isFalse();
        store.observeRoutePlan("user-a", plan(true));
        assertThat(store.checkTryOn("user-a", 202L).allowed()).isTrue();
        assertThat(store.checkTryOn("user-a", 101L).allowed()).isFalse();
    }

    @Test
    void locksOnlyTheSelectedOptionAndRequiresTryOnConsent() {
        FashionRecommendationActionStore store = new FashionRecommendationActionStore();
        OutfitRecommendationResult recommendation = recommendation();
        store.open("user-a", recommendation);

        assertThat(store.checkTryOn("user-a", 101L).allowed()).isFalse();
        assertThat(store.select("user-a", 2)).get().satisfies(selection -> {
            assertThat(selection.rank()).isEqualTo(2);
            assertThat(selection.itemIds()).containsExactly(202L);
        });
        assertThat(store.checkTryOn("user-a", 202L).allowed()).isFalse();

        store.observeRoutePlan("user-a", plan(true));
        assertThat(store.checkTryOn("user-a", 202L).allowed()).isTrue();
        assertThat(store.checkTryOn("user-a", 101L).allowed()).isFalse();
        store.markTryOnSubmitted("user-a");
        assertThat(store.checkTryOn("user-a", 202L)).satisfies(guard -> {
            assertThat(guard.allowed()).isFalse();
            assertThat(guard.message()).contains("不能重复提交");
        });
    }

    @Test
    void selectsOnlyTheExactOptionFromTheDisplayedRecommendationAndAllowsItsRetry() {
        FashionRecommendationActionStore store = new FashionRecommendationActionStore();
        store.open("user-a", recommendation());

        assertThat(store.selectOption("user-a", "old-recommendation", "option-2")).isEmpty();
        assertThat(store.selectOption("user-a", "recommendation-1", "forged-option")).isEmpty();
        assertThat(store.selectOption("user-a", "recommendation-1", "option-2")).get()
                .satisfies(selection -> {
                    assertThat(selection.rank()).isEqualTo(2);
                    assertThat(selection.itemIds()).containsExactly(202L);
                });
        assertThat(store.selectOption("user-a", "recommendation-1", "option-2")).isPresent();
        assertThat(store.selectOption("user-a", "recommendation-1", "option-1")).isEmpty();
    }

    @Test
    void ordinaryConfirmationDoesNotAuthorizeBeforeAnOptionIsSelected() {
        FashionRecommendationActionStore store = new FashionRecommendationActionStore();
        store.open("user-a", recommendation());
        store.observeRoutePlan("user-a", plan(false));

        assertThat(store.snapshot("user-a")).get()
                .extracting(FashionRecommendationActionStore.Snapshot::status)
                .isEqualTo("AWAITING_OPTION_SELECTION");
        assertThat(store.checkTryOn("user-a", 101L).allowed()).isFalse();
    }

    @Test
    void directTryOnRequiresAnExplicitOneShotUserRequest() {
        FashionRecommendationActionStore store = new FashionRecommendationActionStore();

        assertThat(store.checkTryOn("user-a", 101L).allowed()).isFalse();
        store.observeRoutePlan("user-a", plan(true, "TRY_ON", "virtual_try_on_wardrobe_item", "PERSONAL_WARDROBE"));
        assertThat(store.checkTryOn("user-a", 101L).allowed()).isTrue();
        assertThat(store.checkTryOn("user-a", 101L)).satisfies(guard -> {
            assertThat(guard.allowed()).isFalse();
            assertThat(guard.message()).contains("明确的试穿请求");
        });
    }

    @Test
    void unrelatedRequestClearsUnusedDirectTryOnPermission() {
        FashionRecommendationActionStore store = new FashionRecommendationActionStore();

        store.observeRoutePlan("user-a", plan(false));
        store.observeRoutePlan("user-a", plan(false, "OUTFIT_BOARD", "compose_outfit_board", "PERSONAL_WARDROBE"));

        assertThat(store.checkTryOn("user-a", 101L).allowed()).isFalse();
    }

    @Test
    void explicitPartialGarmentReplacementOverridesPreviousOutfitSelection() {
        FashionRecommendationActionStore store = new FashionRecommendationActionStore();
        store.open("user-a", recommendation());
        store.select("user-a", 1);

        store.observeRoutePlan("user-a", plan(true, "REPLACE_GARMENT", "virtual_try_on_wardrobe_item", "PERSONAL_WARDROBE"));

        assertThat(store.snapshot("user-a")).isEmpty();
        assertThat(store.checkTryOn("user-a", 202L).allowed()).isTrue();
        assertThat(store.checkTryOn("user-a", 202L).allowed()).isFalse();
    }

    @Test
    void naturalPartialReplacementAfterWholeOutfitTryOnClearsTheOldSelectionGuard() {
        FashionRecommendationActionStore store = new FashionRecommendationActionStore();
        store.open("user-a", recommendation());
        store.select("user-a", 1);
        store.observeRoutePlan("user-a", plan(true, "REPLACE_GARMENT", "virtual_try_on_wardrobe_item", "PERSONAL_WARDROBE"));

        assertThat(store.snapshot("user-a")).isEmpty();
        assertThat(store.checkTryOn("user-a", 202L).allowed()).isTrue();
    }

    @Test
    void missingPersonalOutfitWaitsForExternalPermissionAndDeclineClearsIt() {
        FashionRecommendationActionStore store = new FashionRecommendationActionStore();
        OutfitRecommendationResult missing = new OutfitRecommendationResult(
                "recommendation-missing", 0L, List.of(),
                new OutfitRecommendationResult.MissingItem(
                        "BOTTOM", "个人衣柜没有可用下装", 0, 0d), Instant.now());

        store.open("user-a", missing);

        assertThat(store.snapshot("user-a")).get().satisfies(snapshot -> {
            assertThat(snapshot.status()).isEqualTo("AWAITING_EXTERNAL_PERMISSION");
            assertThat(snapshot.selectedItemCount()).isZero();
        });
        assertThat(store.contextFor("user-a"))
                .contains("AWAITING_EXTERNAL_PERMISSION", "明确同意", "find_external_outfits");
        LlmToolRoutePlanner.Plan confirmation = plan(false, "CONFIRM_EXTERNAL_SEARCH",
                "find_external_outfits", "EXTERNAL_CANDIDATE");
        assertThat(store.authorizeExternalSearch("user-a", confirmation)).isTrue();
        assertThat(store.authorizeExternalSearch("user-a", plan(false, "SEARCH_EXTERNAL_CANDIDATES",
                "find_external_outfits", "EXTERNAL_CANDIDATE"))).isFalse();

        store.observeRoutePlan("user-a", plan(false, "DECLINE_EXTERNAL_SEARCH", "", "UNSPECIFIED"));

        assertThat(store.snapshot("user-a")).isEmpty();
    }

    private static OutfitRecommendationResult recommendation() {
        OutfitRecommendationResult.Option first = option("option-1", 1, 101L, "白色短袖");
        OutfitRecommendationResult.Option second = option("option-2", 2, 202L, "深蓝直筒裤");
        return new OutfitRecommendationResult("recommendation-1", 0L, List.of(first, second), null, Instant.now());
    }

    private static OutfitRecommendationResult.Option option(String id, int rank, long itemId, String name) {
        return new OutfitRecommendationResult.Option(id, rank,
                List.of(new OutfitRecommendationResult.Item(itemId, "TOP", name, "T_SHIRT", "WHITE",
                        itemId + 1000, "asset-" + itemId, 1)),
                88d, Map.of("evidence", 0.9d), List.of(), name,
                OutfitRenderStatus.SUBMITTED, "", 0, "");
    }

    private static LlmToolRoutePlanner.Plan plan(boolean generateImage) {
        return plan(generateImage, generateImage ? "TRY_ON" : "NONE",
                generateImage ? "virtual_try_on_wardrobe_item" : "", "PERSONAL_WARDROBE");
    }

    private static LlmToolRoutePlanner.Plan plan(
            boolean generateImage, String action, String tool, String source
    ) {
        return new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
                tool == null || tool.isBlank() ? List.of() : List.of(tool), "", action, action,
                java.util.Set.of(), List.of(), source, "UNSPECIFIED",
                LlmToolRoutePlanner.Constraints.empty(), List.of(), generateImage, 1.0);
    }
}
