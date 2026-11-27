package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import java.util.List;
import org.junit.jupiter.api.Test;

class VisualEvidencePolicyTest {
    @Test void verifiedOwnGarmentOutfitsAreGroundedWithoutReuploadingThePhoto(){
        String tool="search_quoted_companions";
        var proof=List.of(ToolExecutionEvidence.retrievalCompleted(tool,"FIXED_GARMENT_COMPANIONS",3),ToolExecutionEvidence.sourceVerified(tool,"TEMPORARY_IMAGE",1),ToolExecutionEvidence.sourceVerified(tool,"EXTERNAL_CANDIDATE",1));
        assertThat(VisualEvidencePolicy.hasGroundedGarmentSearch(proof)).isTrue();
        for(int i=0;i<proof.size();i++){
            var missing=new java.util.ArrayList<>(proof);missing.remove(i);
            assertThat(VisualEvidencePolicy.hasGroundedGarmentSearch(missing)).isFalse();
        }
    }
    @Test void namesOrUnrelatedSourceReceiptsCannotGroundAnOwnGarmentReply(){
        String tool="search_quoted_companions";
        var retrieval=ToolExecutionEvidence.retrievalCompleted(tool,"FIXED_GARMENT_COMPANIONS",3);
        var catalog=ToolExecutionEvidence.sourceVerified(tool,"EXTERNAL_CANDIDATE",1);
        assertThat(VisualEvidencePolicy.hasGroundedGarmentSearch(List.of(retrieval,catalog,ToolExecutionEvidence.sourceVerified(tool,"TEMPORARY_IMAGE",0)))).isFalse();
        assertThat(VisualEvidencePolicy.hasGroundedGarmentSearch(List.of(retrieval,catalog,ToolExecutionEvidence.sourceVerified("other_tool","TEMPORARY_IMAGE",1)))).isFalse();
        assertThat(VisualEvidencePolicy.hasGroundedGarmentSearch(List.of(catalog,ToolExecutionEvidence.sourceVerified(tool,"TEMPORARY_IMAGE",1)))).isFalse();
    }

    @Test
    void completedTemporaryGarmentSearchGroundsTextOnlyFollowUp() {
        assertThat(VisualEvidencePolicy.hasGroundedGarmentSearch(java.util.List.of(
                com.example.ykdsummer.ai.model.ToolExecutionEvidence.retrievalCompleted(
                        "search_temporary_garment_candidates", "SUCCEEDED", 3)))).isTrue();
        assertThat(VisualEvidencePolicy.hasGroundedGarmentSearch(java.util.List.of(
                com.example.ykdsummer.ai.model.ToolExecutionEvidence.retrievalCompleted(
                        "search_fashion_products", "SUCCEEDED", 3)))).isFalse();
    }
    @Test
    void requiresAnAttachmentForThisImageButAllowsExplicitHistoryLookup() {
        assertThat(VisualEvidencePolicy.requiresCurrentAttachment("请描述这张图片")).isTrue();
        assertThat(VisualEvidencePolicy.requiresCurrentAttachment("描述一下上一张图片")).isFalse();
    }

    @Test
    void requiresAnAttachmentForNaturalLanguageThisImageReference() {
        assertThat(VisualEvidencePolicy.requiresCurrentAttachment("描述一下这个图")).isTrue();
    }

    @Test
    void doesNotRequireInspectionForHistoricalTryOnRevision() {
        String prompt = "刚才这张效果图里的米白针织Polo我满意了，现在只把裤子换成深灰宽松阔腿裤，"
                + "保留上衣和背景不变，直接生成新的效果图。";

        assertThat(VisualEvidencePolicy.requiresInspection(
                prompt, prompt + "\n## 本轮图片资源\n- 历史结果仅作为换装状态引用"))
                .isFalse();
    }

    @Test
    void stillRequiresInspectionForCurrentImageDescription() {
        assertThat(VisualEvidencePolicy.requiresInspection(
                "请描述这张图片", "请描述这张图片\n## 本轮图片资源\n- image assetId=img_test"))
                .isTrue();
    }

    @Test
    void acceptsOnlyStructuredInspectionEvidence() {
        assertThat(VisualEvidencePolicy.hasInspectionEvidence(List.of())).isFalse();
        assertThat(VisualEvidencePolicy.hasInspectionEvidence(List.of(
                ToolExecutionEvidence.imageInspected("inspect_image")))).isTrue();
    }
}
