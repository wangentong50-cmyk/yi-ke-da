package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import java.util.Locale;
import org.springframework.stereotype.Component;

/** Backend policy for generic image generation, driven only by a validated semantic route plan. */
@Component
public class FashionImageGenerationGate {
    private final boolean enabled;

    public FashionImageGenerationGate() {
        this(true);
    }

    private FashionImageGenerationGate(boolean enabled) {
        this.enabled = enabled;
    }

    /** Test/compatibility instance that leaves non-Agent image generation untouched. */
    public static FashionImageGenerationGate disabled() {
        return new FashionImageGenerationGate(false);
    }

    /**
     * The route planner owns language understanding. This boundary only checks
     * the already validated plan and the caller's user scope; it never scans
     * either the user's sentence or the generated image prompt for keywords.
     */
    public Decision check(String userId, LlmToolRoutePlanner.Plan plan) {
        if (!enabled) return Decision.permit();
        if (userId == null || userId.isBlank() || "unknown".equalsIgnoreCase(userId)) {
            return Decision.reject("当前会话身份不可用，暂时不能生成图片。");
        }
        boolean authorizedConceptPlan = plan != null
                && plan.decision() == LlmToolRoutePlanner.Decision.ROUTE
                && plan.selectedTools().contains("generate_image")
                && plan.generateImage()
                && (semanticLabel(plan.intent(), "GENERATE_CONCEPT_IMAGE")
                || semanticLabel(plan.action(), "GENERATE_CONCEPT_IMAGE")
                || semanticLabel(plan.intent(), "GENERATE_IMAGE")
                || semanticLabel(plan.action(), "GENERATE_IMAGE"));
        if (authorizedConceptPlan) return Decision.permit();
        return Decision.reject("当前任务计划没有授权通用概念生图。请先完成真实衣物检索或试穿流程，"
                + "或者由任务规划器明确将本轮识别为概念图生成。");
    }

    public void clear(String userId) {
        // There is no request text or transient permission state to clear.
    }

    private static boolean semanticLabel(String value, String expected) {
        return value != null && expected.equals(value.strip().toUpperCase(Locale.ROOT));
    }

    public record Decision(boolean allowed, String message) {
        public static Decision permit() {
            return new Decision(true, "");
        }

        public static Decision reject(String message) {
            return new Decision(false, message);
        }
    }
}
