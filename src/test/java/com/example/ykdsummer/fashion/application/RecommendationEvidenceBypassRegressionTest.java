package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.domain.OutfitRecommendationResult;
import com.example.ykdsummer.fashion.domain.OutfitRenderStatus;
import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Replays the incident where a request for real garment images bypassed retrieval and reached generic image
 * generation. These assertions are the service-side RECOMMENDATION_EVIDENCE_BYPASS safety net.
 */
class RecommendationEvidenceBypassRegressionTest {

    @Test
    void realGarmentImageRequestsCannotAuthorizeGenericGeneration() {
        FashionImageGenerationGate gate = new FashionImageGenerationGate();

        assertThat(gate.check("user-a", plan("OUTFIT_BOARD", true, "generate_image")))
                .satisfies(decision -> {
                    assertThat(decision.allowed()).isFalse();
                    assertThat(decision.message()).contains("任务计划没有授权");
                });

        assertThat(gate.check("user-a", plan("SEARCH_PERSONAL_WARDROBE", false, "generate_image")).allowed())
                .isFalse();
    }

    @Test
    void conceptGenerationMustBeAuthorizedByTheCurrentRoutePlan() {
        FashionImageGenerationGate gate = new FashionImageGenerationGate();

        assertThat(gate.check("user-a", plan("GENERATE_CONCEPT_IMAGE", true, "generate_image")).allowed()).isTrue();
        assertThat(gate.check("user-a", null).allowed()).isFalse();
    }

    @Test
    void recommendationTryOnRequiresSelectionConsentAndRejectsDuplicateSubmission() {
        FashionRecommendationActionStore actions = new FashionRecommendationActionStore();
        actions.open("user-a", recommendation());

        assertThat(actions.checkTryOn("user-a", 101L).allowed()).isFalse();
        assertThat(actions.select("user-a", 1)).isPresent();
        assertThat(actions.checkTryOn("user-a", 101L).allowed()).isFalse();
        assertThat(actions.checkTryOn("user-a", 202L).allowed()).isFalse();

        actions.observeRoutePlan("user-a", tryOnPlan());
        assertThat(actions.checkTryOn("user-a", 101L).allowed()).isTrue();
        actions.markTryOnSubmitted("user-a");

        assertThat(actions.checkTryOn("user-a", 101L)).satisfies(guard -> {
            assertThat(guard.allowed()).isFalse();
            assertThat(guard.message()).contains("不能重复提交");
        });
    }

    @Test
    void directWardrobeTryOnAlsoRequiresOneExplicitUserTurn() {
        FashionRecommendationActionStore actions = new FashionRecommendationActionStore();

        assertThat(actions.checkTryOn("user-a", 101L).allowed()).isFalse();
        actions.observeRoutePlan("user-a", tryOnPlan());
        assertThat(actions.checkTryOn("user-a", 101L).allowed()).isTrue();
        assertThat(actions.checkTryOn("user-a", 101L).allowed()).isFalse();
    }

    private static OutfitRecommendationResult recommendation() {
        OutfitRecommendationResult.Option option = new OutfitRecommendationResult.Option(
                "option-1",
                1,
                List.of(new OutfitRecommendationResult.Item(
                        101L, "TOP", "白色短袖", "T_SHIRT", "WHITE", 1101L, "asset-101", 1)),
                88d,
                Map.of("evidence", 0.9d),
                List.of(),
                "白色短袖搭配深色下装",
                OutfitRenderStatus.SUBMITTED,
                "",
                0,
                "");
        return new OutfitRecommendationResult(
                "recommendation-1", 0L, List.of(option), null, Instant.now());
    }

    private static LlmToolRoutePlanner.Plan tryOnPlan() {
        return new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
                List.of("virtual_try_on_wardrobe_item"), "", "TRY_ON", "TRY_ON", java.util.Set.of(), List.of(),
                "PERSONAL_WARDROBE", "UNSPECIFIED", LlmToolRoutePlanner.Constraints.empty(), List.of(), true, 1.0);
    }

    private static LlmToolRoutePlanner.Plan plan(String intent, boolean generateImage, String tool) {
        return new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
                List.of(tool), "", intent, intent, java.util.Set.of(), List.of(), "UNSPECIFIED", "UNSPECIFIED",
                LlmToolRoutePlanner.Constraints.empty(), List.of(), generateImage, 1.0);
    }
}
