package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Replays the evidence shapes observed in the 2026-08-05 real iLink failure log. */
class FashionResponseEvidenceGuardLogReplayTest {
    private final FashionResponseEvidenceGuard guard = new FashionResponseEvidenceGuard();

    @Test
    void keepsSubmittedConceptTaskWhileRemovingInventedMarkdownImage() {
        var result = guard.evaluate(
                "wechat-user",
                "生成概念图",
                "任务已提交，稍后自动发你。![结果](https://invented.invalid/result.png)",
                List.of(),
                List.of(ToolExecutionEvidence.taskCreated("generate_image", "PENDING", 1)));

        assertThat(result.requiresRepair()).isFalse();
        assertThat(result.text()).contains("任务已提交").doesNotContain("invented.invalid");
    }

    @Test
    void neverInventsReturnedCandidatesForAnUnprovenSelection() {
        var result = guard.evaluate(
                "wechat-user",
                "第一套",
                "已锁定第1套，真实候选和拼接图已经发给你。",
                List.of(),
                List.of());

        assertThat(result.requiresRepair()).isTrue();
        assertThat(result.fallbackText())
                .contains("没有成功选中新的衣服或方案")
                .doesNotContain("已返回", "已经发给你");
    }

    @Test
    void weatherOnlyAnswerCannotMasqueradeAsARealOutfitRecommendation() {
        var result = guard.evaluate(
                "wechat-user",
                "明天去杭州玩，结合天气给我搭一套",
                "杭州明天较热，推荐第1套白T恤加黑裤子。",
                List.of(),
                List.of());

        assertThat(result.requiresRepair()).isTrue();
        assertThat(result.missingEvidence())
                .contains(FashionResponseEvidenceGuard.Requirement.RETRIEVAL_COMPLETED);
    }

    @Test
    void provenWardrobePreviewPassesWithItsRealAttachment() {
        var result = guard.evaluate(
                "wechat-user",
                "看看我的衣柜",
                "已发你两页衣柜图片。",
                List.of(AiArtifact.transientImage(new byte[]{1, 2, 3}, "衣柜第1页")),
                List.of(ToolExecutionEvidence.retrievalCompleted(
                        "show_wardrobe_items", "REAL_IMAGE_PREVIEW", 2)));

        assertThat(result.decision()).isEqualTo(FashionResponseEvidenceGuard.Decision.ALLOW);
        assertThat(result.missingEvidence()).isEmpty();
    }

    @Test
    void provenSelectionPassesWithoutRequiringAnotherRetrieval() {
        var result = guard.evaluate(
                "wechat-user",
                "第一套",
                "已锁定第1套。",
                List.of(),
                List.of(ToolExecutionEvidence.stateChanged(
                        "select_current_outfit", "SELECTED", 1)));

        assertThat(result.decision()).isEqualTo(FashionResponseEvidenceGuard.Decision.ALLOW);
        assertThat(result.requiredEvidence())
                .containsExactly(FashionResponseEvidenceGuard.Requirement.STATE_CHANGED);
    }
}
