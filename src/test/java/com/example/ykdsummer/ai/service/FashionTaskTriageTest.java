package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.fashion.domain.FashionRequestIntent;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FashionTaskTriageTest {

    @Test
    void keepsSingleRecommendationSimpleEvenWhenItNamesTopAndBottom() {
        var result = FashionTaskTriage.classify(personalRecommendation(),
                plan(LlmToolRoutePlanner.Decision.ROUTE, "RECOMMEND_OUTFIT",
                        "PERSONAL_WARDROBE", List.of("recommend_outfits_from_wardrobe"),
                        List.of(), false));

        assertThat(result.taskClass()).isEqualTo(FashionTaskTriage.TaskClass.SIMPLE);
        assertThat(result.needsMultiAgentPlanning()).isFalse();
    }

    @Test
    void marksComparisonAndCrossSourceWorkAsComplex() {
        var comparison = FashionTaskTriage.classify(personalRecommendation(),
                plan(LlmToolRoutePlanner.Decision.ROUTE, "RECOMMEND_OUTFIT",
                        "PERSONAL_WARDROBE", List.of("recommend_outfits_from_wardrobe",
                                "review_current_outfits", "show_selected_outfit_board"),
                        List.of("formal", "comfort", "color"), false));
        var cross = FashionTaskTriage.classify(analysis(
                FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT,
                FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE, false),
                plan(LlmToolRoutePlanner.Decision.ROUTE, "RECOMMEND_OUTFIT",
                        "CROSS_SOURCE", List.of("recommend_cross_source_companion"),
                        List.of(), false));

        assertThat(comparison.taskClass()).isEqualTo(FashionTaskTriage.TaskClass.COMPLEX);
        assertThat(cross.taskClass()).isEqualTo(FashionTaskTriage.TaskClass.COMPLEX);
    }

    @Test
    void separatesClarificationAndLongRunningMediaWork() {
        var clarify = FashionTaskTriage.classify(analysis(
                FashionIntentAnalyzer.Intent.UNKNOWN,
                FashionIntentAnalyzer.SourcePolicy.UNSPECIFIED, true),
                plan(LlmToolRoutePlanner.Decision.CLARIFY, "UNKNOWN",
                        "UNSPECIFIED", List.of(), List.of(), false));
        var async = FashionTaskTriage.classify(analysis(
                FashionIntentAnalyzer.Intent.TRY_ON,
                FashionIntentAnalyzer.SourcePolicy.PERSONAL_WARDROBE, false),
                plan(LlmToolRoutePlanner.Decision.ROUTE, "TRY_ON",
                        "PERSONAL_WARDROBE", List.of("virtual_try_on_wardrobe_item"),
                        List.of(), true));

        assertThat(clarify.taskClass()).isEqualTo(FashionTaskTriage.TaskClass.CLARIFY);
        assertThat(async.taskClass()).isEqualTo(FashionTaskTriage.TaskClass.ASYNC);
    }

    @Test
    void treatsReviewAsComplexAndRequiresCritic() {
        var result = FashionTaskTriage.classify(analysis(
                FashionIntentAnalyzer.Intent.REVIEW,
                FashionIntentAnalyzer.SourcePolicy.UNSPECIFIED, false),
                plan(LlmToolRoutePlanner.Decision.ROUTE, "REVIEW",
                        "UNSPECIFIED", List.of("review_current_outfits"),
                        List.of("formal", "comfort", "color"), false));

        assertThat(result.taskClass()).isEqualTo(FashionTaskTriage.TaskClass.COMPLEX);
        assertThat(result.needsMultiAgentPlanning()).isTrue();
        assertThat(result.reasons()).contains("critic_required");
    }

    private static FashionIntentAnalyzer.Analysis personalRecommendation() {
        return analysis(FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT,
                FashionIntentAnalyzer.SourcePolicy.PERSONAL_WARDROBE, false);
    }

    private static FashionIntentAnalyzer.Analysis analysis(
            FashionIntentAnalyzer.Intent intent,
            FashionIntentAnalyzer.SourcePolicy source,
            boolean clarify
    ) {
        return new FashionIntentAnalyzer.Analysis(intent, source,
                FashionRequestIntent.Entity.UNKNOWN,
                clarify ? Set.of("intent") : Set.of(), clarify,
                clarify ? "请补充目标" : "",
                clarify ? "CLARIFY" : "RECOMMEND_PERSONAL");
    }

    private static LlmToolRoutePlanner.Plan plan(
            LlmToolRoutePlanner.Decision decision,
            String intent,
            String source,
            List<String> tools,
            List<String> hardConstraints,
            boolean generateImage
    ) {
        List<LlmToolRoutePlanner.Step> steps = tools.stream()
                .map(tool -> new LlmToolRoutePlanner.Step(tool, tool, tool, List.of()))
                .toList();
        return new LlmToolRoutePlanner.Plan(
                decision, tools, "", intent, intent, Set.of(), List.of(), source, "UNSPECIFIED",
                new LlmToolRoutePlanner.Constraints("", Set.copyOf(hardConstraints), Set.of()),
                steps, generateImage, 1.0);
    }
}
