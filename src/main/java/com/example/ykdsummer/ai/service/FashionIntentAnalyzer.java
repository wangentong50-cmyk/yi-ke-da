package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.fashion.domain.FashionRequestIntent;
import java.util.Set;

/** Projects the validated LLM RoutePlan into the typed contract used by downstream agents. */
final class FashionIntentAnalyzer {

    enum Intent {
        CONVERSATION,
        WEATHER,
        TIME,
        WARDROBE_INTAKE,
        WARDROBE_DRAFT_REVIEW,
        SEARCH_PUBLIC_REFERENCE,
        SEARCH_SCOPE,
        SEARCH_WARDROBE,
        RECOMMEND_OUTFIT,
        REVIEW,
        REMINDER,
        EXPLAIN_OUTFIT_SOURCE,
        SELECT_OUTFIT,
        TRY_ON,
        GENERATE_CONCEPT_IMAGE,
        PERSON_TEMPLATE_UPDATE,
        UNKNOWN
    }

    enum SourcePolicy {
        UNSPECIFIED,
        PERSONAL_WARDROBE,
        EXTERNAL_CANDIDATE,
        PUBLIC_REFERENCE,
        TEMPORARY_IMAGE,
        CROSS_SOURCE
    }

    record Analysis(
            Intent intent,
            SourcePolicy sourcePolicy,
            FashionRequestIntent.Entity targetEntity,
            Set<String> missingFields,
            boolean needsClarification,
            String clarificationQuestion,
            String routeAction
    ) {
        Analysis {
            if (intent == null) throw new IllegalArgumentException("intent is required");
            if (sourcePolicy == null) throw new IllegalArgumentException("sourcePolicy is required");
            if (targetEntity == null) throw new IllegalArgumentException("targetEntity is required");
            missingFields = missingFields == null ? Set.of() : Set.copyOf(missingFields);
            clarificationQuestion = clarificationQuestion == null ? "" : clarificationQuestion;
            routeAction = routeAction == null ? "" : routeAction;
        }

        boolean isToolEligible() {
            return !needsClarification && intent != Intent.UNKNOWN;
        }
    }

    private FashionIntentAnalyzer() { }

    static Analysis analyze(LlmToolRoutePlanner.Plan plan) {
        if (plan == null) throw new IllegalArgumentException("RoutePlan is required");
        Intent intent = parseEnum(Intent.class, plan.intent(), Intent.UNKNOWN);
        SourcePolicy source = parseEnum(SourcePolicy.class, plan.source(), SourcePolicy.UNSPECIFIED);
        FashionRequestIntent.Entity target = parseEnum(
                FashionRequestIntent.Entity.class, plan.targetSlot(), FashionRequestIntent.Entity.UNKNOWN);
        boolean clarify = plan.decision() == LlmToolRoutePlanner.Decision.CLARIFY;
        Set<String> missing = clarify ? Set.of("llm_clarification") : Set.of();
        return new Analysis(intent, source, target, missing, clarify,
                clarify ? plan.clarificationQuestion() : "", plan.action());
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String value, E fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return Enum.valueOf(type, value.strip().toUpperCase(java.util.Locale.ROOT).replace('-', '_'));
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }
}
