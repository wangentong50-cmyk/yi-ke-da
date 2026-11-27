package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import org.springframework.stereotype.Component;

/** Validates a retrieval tool's fixed source against its structured argument and active plan. */
@Component
public class FashionSearchScopeResolver {

    public String require(FashionSearchScope expected, String provided) {
        FashionSearchScope actual = FashionSearchScope.parse(provided);
        if (actual != expected) {
            return "检索参数无效：当前工具要求 sourceScope=" + expected.code() + "。";
        }

        var plan = AgentSessionContext.currentRoutePlan();
        if (plan == null || plan.source() == null || plan.source().isBlank()
                || "UNSPECIFIED".equalsIgnoreCase(plan.source())) {
            return "";
        }
        if ("CROSS_SOURCE".equalsIgnoreCase(plan.source())
                && (expected == FashionSearchScope.PERSONAL_WARDROBE
                || expected == FashionSearchScope.EXTERNAL_CANDIDATE)) {
            return "";
        }

        FashionSearchScope planned = FashionSearchScope.parse(plan.source());
        return planned == expected ? ""
                : "本轮结构化任务计划要求 source=" + plan.source()
                + "，不能调用 sourceScope=" + expected.code() + " 的检索工具。";
    }
}
