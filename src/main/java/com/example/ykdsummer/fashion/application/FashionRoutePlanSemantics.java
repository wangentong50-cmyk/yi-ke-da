package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import java.util.Locale;
import java.util.Set;

/** Shared semantic labels emitted by the LLM planner and consumed by backend workflow adapters. */
public final class FashionRoutePlanSemantics {
    private static final Set<String> REPLACEMENT_ACTIONS = Set.of(
            "MORE_OPTIONS", "REPLACE_GARMENT", "REFINE_RECOMMENDATION");
    public static final Set<String> EXTERNAL_SEARCH_ACTIONS = Set.of(
            "SEARCH_EXTERNAL_CANDIDATES", "CONFIRM_EXTERNAL_SEARCH", "MORE_OPTIONS", "REPLACE_GARMENT", "REFINE_RECOMMENDATION");

    private FashionRoutePlanSemantics() { }

    public static boolean externalSearch(LlmToolRoutePlanner.Plan plan) {
        return plan!=null&&plan.decision()==LlmToolRoutePlanner.Decision.ROUTE
                &&usesSource(plan,"EXTERNAL_CANDIDATE")&&plan.selectedTools().contains("find_external_outfits")
                &&EXTERNAL_SEARCH_ACTIONS.contains(normalize(plan.action()));
    }

    public static String instructions() {
        return "\nfind_external_outfits的action只能从"+EXTERNAL_SEARCH_ACTIONS.stream().sorted().toList()
                +"选择；首次SEARCH_EXTERNAL_CANDIDATES，确认外部来源CONFIRM_EXTERNAL_SEARCH，同条件换一批MORE_OPTIONS，改条件REFINE_RECOMMENDATION。";
    }
    public static String channelInstructions() {
        var owner=RecommendationPreferenceContext.current();
        if(owner==null||!owner.userId().startsWith("storefront:"))return "";
        return "\n当前可信渠道是门店网页导购，普通找款/整套推荐的默认货源已确定为EXTERNAL_CANDIDATE。顾客未指定来源时直接按该来源检索，不追问‘自己的衣橱还是外部候选’，也不要求再授权默认货源。明确使用本人照片/个人衣橱时遵循该意图和已核验引用；此默认值不授权上传、改图、试穿或写记忆，也不取消颜色和品类要求。";
    }

    public static boolean requestsReplacement(LlmToolRoutePlanner.Plan plan) {
        return plan != null && (REPLACEMENT_ACTIONS.contains(normalize(plan.action()))
                || REPLACEMENT_ACTIONS.contains(normalize(plan.intent())));
    }

    public static boolean usesSource(LlmToolRoutePlanner.Plan plan, String source) {
        return plan != null && source != null && source.equalsIgnoreCase(plan.source());
    }

    private static String normalize(String value) {
        return value == null ? "" : value.strip().toUpperCase(Locale.ROOT);
    }
}
