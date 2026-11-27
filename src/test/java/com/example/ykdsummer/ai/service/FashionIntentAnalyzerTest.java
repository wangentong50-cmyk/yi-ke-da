package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.orchestration.AgentToolCatalog;
import com.example.ykdsummer.fashion.domain.FashionRequestIntent;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FashionIntentAnalyzerTest {

    @Test
    void projectsClarificationRoutePlanWithoutAuthorizingTools() {
        var analysis = FashionIntentAnalyzer.analyze(plan(
                LlmToolRoutePlanner.Decision.CLARIFY, "SEARCH_SCOPE", "UNSPECIFIED",
                "UNSPECIFIED", List.of(), List.of(), Set.of(), Set.of(), false,
                "这次优先从你的衣柜找，还是从外部候选找？"));

        assertThat(analysis.intent()).isEqualTo(FashionIntentAnalyzer.Intent.SEARCH_SCOPE);
        assertThat(analysis.sourcePolicy()).isEqualTo(FashionIntentAnalyzer.SourcePolicy.UNSPECIFIED);
        assertThat(analysis.needsClarification()).isTrue();
        assertThat(analysis.clarificationQuestion()).contains("衣柜找");
        assertThat(analysis.isToolEligible()).isFalse();
    }

    @Test
    void projectsTargetAndSourceFromValidatedRoutePlan() {
        var analysis = FashionIntentAnalyzer.analyze(plan(
                LlmToolRoutePlanner.Decision.ROUTE, "SEARCH_WARDROBE", "PERSONAL_WARDROBE",
                "BOTTOM", List.of("show_wardrobe_items"), List.of("WARDROBE_SEARCH"),
                Set.of("宽松"), Set.of("通勤"), false, ""));

        assertThat(analysis.intent()).isEqualTo(FashionIntentAnalyzer.Intent.SEARCH_WARDROBE);
        assertThat(analysis.sourcePolicy()).isEqualTo(FashionIntentAnalyzer.SourcePolicy.PERSONAL_WARDROBE);
        assertThat(analysis.targetEntity()).isEqualTo(FashionRequestIntent.Entity.BOTTOM);
        assertThat(analysis.routeAction()).isEqualTo("SEARCH_WARDROBE");
        assertThat(analysis.isToolEligible()).isTrue();
    }

    @Test
    void projectsCrossSourceRecommendationWithoutTreatingPlanAsBackendAuthorization() {
        var analysis = FashionIntentAnalyzer.analyze(plan(
                LlmToolRoutePlanner.Decision.ROUTE, "RECOMMEND_OUTFIT", "CROSS_SOURCE",
                "BOTTOM", List.of("recommend_cross_source_companion"), List.of("CROSS_SOURCE_OUTFIT"),
                Set.of("深色"), Set.of("通勤"), false, ""));

        assertThat(analysis.intent()).isEqualTo(FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT);
        assertThat(analysis.sourcePolicy()).isEqualTo(FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE);
        assertThat(analysis.targetEntity()).isEqualTo(FashionRequestIntent.Entity.BOTTOM);
        assertThat(analysis.isToolEligible()).isTrue();
        assertThat(AgentToolCatalog.require("recommend_cross_source_companion").risk())
                .isEqualTo(AgentToolCatalog.Risk.READ_ONLY);
    }

    @Test
    void unknownPlanIntentMapsToUnknownRatherThanInferringFromText() {
        var analysis = FashionIntentAnalyzer.analyze(plan(
                LlmToolRoutePlanner.Decision.ROUTE, "UNRECOGNIZED", "UNSPECIFIED",
                "UNSPECIFIED", List.of(), List.of(), Set.of(), Set.of(), false, ""));

        assertThat(analysis.intent()).isEqualTo(FashionIntentAnalyzer.Intent.UNKNOWN);
        assertThat(analysis.isToolEligible()).isFalse();
    }

    private static LlmToolRoutePlanner.Plan plan(
            LlmToolRoutePlanner.Decision decision,
            String intent,
            String source,
            String targetSlot,
            List<String> tools,
            List<String> capabilityPackages,
            Set<String> hard,
            Set<String> soft,
            boolean generateImage,
            String question
    ) {
        Set<AgentToolCatalog.CapabilityPackage> packages = capabilityPackages.stream()
                .map(AgentToolCatalog.CapabilityPackage::valueOf)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        List<LlmToolRoutePlanner.Step> steps = tools.stream()
                .map(tool -> new LlmToolRoutePlanner.Step(tool, tool, tool, List.of()))
                .toList();
        return new LlmToolRoutePlanner.Plan(
                decision, tools, question, intent, intent, packages, List.of(),
                source, targetSlot, new LlmToolRoutePlanner.Constraints("", hard, soft),
                steps, generateImage, 1.0);
    }
}
