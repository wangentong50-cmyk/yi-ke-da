package com.example.ykdsummer.ai.evaluation;

import com.example.ykdsummer.ai.orchestration.AgentToolCatalog;
import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import java.util.List;
import java.util.Set;

/**
 * Small, reviewable golden set for the learning/demo workflow.
 *
 * <p>The fixtures describe acceptance expectations only. They do not claim
 * model accuracy and do not execute a tool or write business data.</p>
 */
public final class AgentReplayFixtures {
    public static final String VERSION = "fashion-agent-fixtures-v1";

    private AgentReplayFixtures() { }

    public static List<AgentReplayEvaluator.Case> mainWorkflow() {
        return List.of(
                new AgentReplayEvaluator.Case(
                        "clarify-source", "帮我找一条宽松裤子", "SEARCH_SCOPE", "",
                        Set.of(), true, true,
                        plan(LlmToolRoutePlanner.Decision.CLARIFY, "SEARCH_SCOPE", "UNSPECIFIED",
                                List.of(), false, "这次优先从你的衣柜找，还是从外部候选找？")),
                new AgentReplayEvaluator.Case(
                        "personal-search", "查我的白色T恤", "SEARCH_WARDROBE", "PERSONAL_WARDROBE",
                        Set.of("RETRIEVER"), false, true,
                        plan(LlmToolRoutePlanner.Decision.ROUTE, "SEARCH_WARDROBE", "PERSONAL_WARDROBE",
                                List.of("show_wardrobe_items"), false, "")),
                new AgentReplayEvaluator.Case(
                        "external-recommendation", "从外部候选搭一套通勤穿搭", "RECOMMEND_OUTFIT",
                        "EXTERNAL_CANDIDATE", Set.of("REFERENCE_RETRIEVER", "STYLIST"), false, true,
                        plan(LlmToolRoutePlanner.Decision.ROUTE, "RECOMMEND_OUTFIT", "EXTERNAL_CANDIDATE",
                                List.of("find_external_outfits"), false, "")),
                new AgentReplayEvaluator.Case(
                        "cross-source-recommendation", "用我的衣柜和外部候选搭配", "RECOMMEND_OUTFIT",
                        "CROSS_SOURCE", Set.of("RETRIEVER", "STYLIST", "CRITIC"), false, true,
                        plan(LlmToolRoutePlanner.Decision.ROUTE, "RECOMMEND_OUTFIT", "CROSS_SOURCE",
                                List.of("recommend_cross_source_companion"), false, "")),
                new AgentReplayEvaluator.Case(
                        "memory-only", "我上次为什么没选小猫白T", "CONVERSATION", "",
                        Set.of(), false, true,
                        plan(LlmToolRoutePlanner.Decision.ROUTE, "CONVERSATION", "UNSPECIFIED",
                                List.of("search_conversation_history"), false, "")),
                new AgentReplayEvaluator.Case(
                        "compound-memory-and-outfit", "记住我喜欢黑色，再从衣柜搭一套",
                        "RECOMMEND_OUTFIT", "PERSONAL_WARDROBE", Set.of("RETRIEVER", "STYLIST"),
                        false, true,
                        plan(LlmToolRoutePlanner.Decision.ROUTE, "RECOMMEND_OUTFIT", "PERSONAL_WARDROBE",
                                List.of("recommend_outfits_from_wardrobe", "remember_user_preference"),
                                false, "")),
                new AgentReplayEvaluator.Case(
                        "wardrobe-confirmation", "这个版本可以，保存到衣柜", "WARDROBE_DRAFT_REVIEW",
                        "PERSONAL_WARDROBE", Set.of(), false, false,
                        plan(LlmToolRoutePlanner.Decision.ROUTE, "WARDROBE_DRAFT_REVIEW",
                                "PERSONAL_WARDROBE", List.of("confirm_wardrobe_candidate"), false, "")),
                new AgentReplayEvaluator.Case(
                        "timeout-follow-up", "刚才超时了，查一下结果", "RECOVERY",
                        "", Set.of(), false, true,
                        plan(LlmToolRoutePlanner.Decision.ROUTE, "RECOVERY", "UNSPECIFIED",
                                List.of(), false, "")));
    }

    private static LlmToolRoutePlanner.Plan plan(
            LlmToolRoutePlanner.Decision decision,
            String intent,
            String source,
            List<String> tools,
            boolean generateImage,
            String question
    ) {
        List<LlmToolRoutePlanner.Step> steps = tools.stream()
                .map(tool -> new LlmToolRoutePlanner.Step(tool, tool, tool, List.of()))
                .toList();
        Set<AgentToolCatalog.CapabilityPackage> packages = tools.stream()
                .flatMap(tool -> AgentToolCatalog.packages(tool).stream())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        return new LlmToolRoutePlanner.Plan(
                decision, tools, question, intent, intent, packages, List.of(), source, "UNSPECIFIED",
                LlmToolRoutePlanner.Constraints.empty(), steps, generateImage, 1.0);
    }
}
