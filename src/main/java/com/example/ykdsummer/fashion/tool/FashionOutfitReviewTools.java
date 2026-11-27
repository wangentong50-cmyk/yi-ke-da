package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.tool.AiTool;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.OutfitRecommendationReviewService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;

/** Read-only review terminal for the current saved outfit recommendation. */
@Component
@ConditionalOnBean(OutfitRecommendationReviewService.class)
public final class FashionOutfitReviewTools implements AiTool {
    private final OutfitRecommendationReviewService reviews;
    private final ToolArtifactCollector artifacts;

    public FashionOutfitReviewTools(
            OutfitRecommendationReviewService reviews,
            ToolArtifactCollector artifacts
    ) {
        this.reviews = reviews;
        this.artifacts = artifacts;
    }

    @Tool(name = "review_current_outfits", description =
            "用户要求对刚才已经生成的个人衣橱搭配逐套打分、比较正式度/舒适度/颜色协调性、指出不合格项或最需要修改的一套时调用。"
            + "只读取当前已保存的真实搭配和衣橱属性，不重新推荐、不替换衣服、不生成图片、不修改状态。"
            + "如果属性不完整，必须在结果中明确证据缺口和置信度，不得凭图片印象编造材质、版型或评分依据。")
    public String reviewCurrentOutfits(
            @ToolParam(required = false, description = "可选：只评审第几套；不传则评审当前全部方案。") Integer optionRank
    ) {
        String userId = artifacts.userId();
        if (userId == null || userId.isBlank() || "unknown".equalsIgnoreCase(userId)) {
            return "当前会话身份不可用，暂时不能读取真实搭配进行评审。";
        }
        try {
            OutfitRecommendationReviewService.ReviewResult result = reviews.review(userId, optionRank);
            if (result.completed()) {
                artifacts.recordEvidence(new ToolExecutionEvidence(
                        "REVIEW_COMPLETED", "review_current_outfits", "DETERMINISTIC_WARDROBE_ATTRIBUTES",
                        Math.max(1, result.options().size())));
            }
            return reviews.userFacingText(result);
        } catch (RuntimeException failure) {
            return "当前搭配的真实属性评审暂时读取失败，我不会根据图片印象猜测分数，请稍后再试。";
        }
    }
}
