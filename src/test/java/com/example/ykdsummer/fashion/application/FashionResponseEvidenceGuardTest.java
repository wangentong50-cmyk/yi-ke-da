package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FashionResponseEvidenceGuardTest {
    @Test void aTypedSourceRejectionPreservesTheSpecificRecoveryInsteadOfAskingForBlindRetry() {
        var result=guard.evaluate("user","把这套穿到我身上试穿","还不能整套换装",List.of(),
            List.of(ToolExecutionEvidence.taskRejected("virtual_try_on_selected_outfit","GARMENT_SOURCE_CHANGED")));
        assertThat(result.missingEvidence()).contains(FashionResponseEvidenceGuard.Requirement.TASK_PROVEN);
        assertThat(result.fallbackText()).contains("原图或版本已变化","试穿未提交").doesNotContain("请稍后再试");
    }
    @Test void replacementDiscoveryDoesNotRequireASelectionCommit() {
        var plan=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
            List.of("search_temporary_garment_candidates"),"","SEARCH_EXTERNAL_CANDIDATES","REPLACE_GARMENT",
            Set.of(),List.of(),"TEMPORARY_IMAGE","BOTTOM",LlmToolRoutePlanner.Constraints.empty(),List.of(),false,.85);
        var result=guard.evaluate("user","保留照片上衣，找下装","找到了6件下装候选",List.of(),
            List.of(ToolExecutionEvidence.retrievalCompleted("search_temporary_garment_candidates","EXTERNAL_CANDIDATE",6)),plan);
        assertThat(result.requiresRepair()).isFalse();
        assertThat(result.requiredEvidence()).contains(FashionResponseEvidenceGuard.Requirement.RETRIEVAL_COMPLETED)
            .doesNotContain(FashionResponseEvidenceGuard.Requirement.STATE_CHANGED);
    }
    @Test void actualReplacementSelectionStillNeedsAStateReceipt() {
        var plan=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
            List.of("search_temporary_garment_candidates","select_temporary_garment_candidate"),"","SELECT_OPTION","REPLACE_GARMENT",
            Set.of(),List.of(),"TEMPORARY_IMAGE","BOTTOM",LlmToolRoutePlanner.Constraints.empty(),List.of(),false,.95);
        var result=guard.evaluate("user","换成第二件","已经换好了",List.of(),
            List.of(ToolExecutionEvidence.retrievalCompleted("search_temporary_garment_candidates","EXTERNAL_CANDIDATE",6)),plan);
        assertThat(result.missingEvidence()).contains(FashionResponseEvidenceGuard.Requirement.STATE_CHANGED);
    }
    @Test void pureDiscoveryCannotClaimThatSelectionHasAlreadyChanged() {
        var plan=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
            List.of("search_temporary_garment_candidates"),"","SEARCH_EXTERNAL_CANDIDATES","REPLACE_GARMENT",
            Set.of(),List.of(),"TEMPORARY_IMAGE","BOTTOM",LlmToolRoutePlanner.Constraints.empty(),List.of(),false,.85);
        var result=guard.evaluate("user","找下装","已经换成第二条裤子",List.of(),
            List.of(ToolExecutionEvidence.retrievalCompleted("search_temporary_garment_candidates","EXTERNAL_CANDIDATE",6)),plan);
        assertThat(result.missingEvidence()).contains(FashionResponseEvidenceGuard.Requirement.STATE_CHANGED);
    }

    @Test
    void pinningImageVersionsDoesNotRequireAnotherSelectionWrite() {
        var plan = new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
                List.of("virtual_try_on_selected_outfit"), "", "TRY_ON_SELECTED_OUTFIT",
                "TRY_ON_SELECTED_OUTFIT", Set.of(), List.of(), "UNSPECIFIED", "UNSPECIFIED",
                LlmToolRoutePlanner.Constraints.empty(), List.of(), true, 0.99);
        var result = new FashionResponseEvidenceGuard().evaluate("user", "把这套穿上",
                "人物模板、上衣和下装图片版本已锁定，正在生成试穿图。", List.of(),
                List.of(ToolExecutionEvidence.taskCreated("virtual_try_on_selected_outfit", "RUNNING", 1)), plan);
        assertThat(result.requiresRepair()).isFalse();
        assertThat(result.requiredEvidence()).doesNotContain(FashionResponseEvidenceGuard.Requirement.STATE_CHANGED);
    }

    @Test
    void pendingExternalConsentRequiresRealRetrievalEvidence() {
        FashionResponseEvidenceGuard.Evaluation result = new FashionResponseEvidenceGuard().evaluate(
                "user", "可以\n[内部证据要求：本轮必须完成外部候选真实检索]",
                "好的，我去外部找", List.of(), List.of());

        assertThat(result.requiresRepair()).isTrue();
        assertThat(result.missingEvidence()).contains(
                FashionResponseEvidenceGuard.Requirement.RETRIEVAL_COMPLETED);
        assertThat(result.repairInstruction()).contains("RoutePlan")
                .doesNotContain("默认先调用");
    }

    private final FashionResponseEvidenceGuard guard = new FashionResponseEvidenceGuard();

    @Test
    void naturalLanguageSourceChoiceDoesNotAuthorizeRetrievalWithoutARoutePlan() {
        FashionResponseEvidenceGuard.Evaluation evaluation = guard.evaluate(
                "user",
                "帮我找一件适合通勤的深色上衣",
                "这次优先从你的衣柜找，还是从外部候选找？",
                List.of(),
                List.of());

        assertThat(evaluation.requiresRepair()).isTrue();
        assertThat(evaluation.requiredEvidence())
                .contains(FashionResponseEvidenceGuard.Requirement.RETRIEVAL_COMPLETED);
        assertThat(evaluation.repairInstruction())
                .doesNotContain("默认先调用")
                .contains("RoutePlan");
    }

    @Test
    void temporaryImageIdentificationWithoutSearchRequiresInspectionButNotRetrieval() {
        String prompt = "图片只作为本次临时参考，帮我用这件上衣搭配一下；先告诉我识别到了什么，不要搜索、保存或生成图片";

        FashionResponseEvidenceGuard.Evaluation withoutInspection = guard.evaluate(
                "user", prompt, "这是一件黑色短袖上衣。", List.of(), List.of());

        assertThat(withoutInspection.requiresRepair()).isTrue();
        assertThat(withoutInspection.requiredEvidence())
                .contains(FashionResponseEvidenceGuard.Requirement.IMAGE_INSPECTED)
                .doesNotContain(FashionResponseEvidenceGuard.Requirement.RETRIEVAL_COMPLETED);
        assertThat(withoutInspection.missingEvidence())
                .contains(FashionResponseEvidenceGuard.Requirement.IMAGE_INSPECTED);
        assertThat(withoutInspection.repairInstruction())
                .contains("analyze_image_garments")
                .contains("不得搜索");

        FashionResponseEvidenceGuard.Evaluation inspected = guard.evaluate(
                "user", prompt, "识别到一件黑色短袖针织上衣，带翻领和前襟纽扣。",
                List.of(), List.of(ToolExecutionEvidence.imageInspected("analyze_image_garments")));

        assertThat(inspected.decision()).isEqualTo(FashionResponseEvidenceGuard.Decision.ALLOW);
        assertThat(inspected.requiredEvidence())
                .doesNotContain(FashionResponseEvidenceGuard.Requirement.RETRIEVAL_COMPLETED);
    }

    @Test
    void acceptsInspectionEvidenceFromTheRoutePlannedInspectImageTool() {
        var plan = new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
                List.of("inspect_image"), "", "DESCRIBE_UPLOADED_GARMENT", "INSPECT_IMAGE",
                Set.of(), List.of(), "TEMPORARY_IMAGE", "UNSPECIFIED",
                LlmToolRoutePlanner.Constraints.empty(), List.of(), false, 0.96);

        var evaluation = guard.evaluate("user-1", "ordinary prompt",
                "图片里是一件蓝色短袖上衣。", List.of(),
                List.of(ToolExecutionEvidence.imageInspected("inspect_image")), plan);

        assertThat(evaluation.requiresRepair()).isFalse();
        assertThat(evaluation.requiredEvidence())
                .contains(FashionResponseEvidenceGuard.Requirement.IMAGE_INSPECTED);
        assertThat(evaluation.observedEvidence()).anyMatch(value -> value.contains("inspect_image"));
    }

    @Test
    void blocksAClaimOfGenerationWhenNoTaskOrImageEvidenceExists() {
        String result = guard.guard("user-1", "这三个都要，生成一套穿搭效果图", "正在生成，稍后发给你", List.of());

        assertThat(result).contains("没有成功提交图片处理")
                .doesNotContain("正在生成，稍后发给你");
    }

    @Test
    void permitsARealCandidateAnswerWhenThisTurnCarriesImages() {
        String result = guard.guard(
                "user-1",
                "帮我找外部下装",
                "已为你找到真实外部候选",
                List.of(AiArtifact.transientImage(new byte[]{1}, "真实候选")),
                List.of(ToolExecutionEvidence.retrievalCompleted(
                        "search_fashion_products", "EXTERNAL_CANDIDATE", 1)));

        assertThat(result).isEqualTo("已为你找到真实外部候选");
    }

    @Test
    void temporaryCandidateSearchCountsAsExternalSourceEvidence() {
        var evaluation = guard.evaluate("user-1", "帮我找配套裤子", "已为你找到四条真实候选裤子。",
                List.of(AiArtifact.transientImage(new byte[]{1}, "裤子")),
                List.of(ToolExecutionEvidence.retrievalCompleted(
                        "search_temporary_garment_candidates", "EXTERNAL_CANDIDATE", 4)),
                externalRoute());

        assertThat(evaluation.requiresRepair()).isFalse();
        assertThat(evaluation.observedEvidence()).anyMatch(detail -> detail.contains("search_temporary_garment_candidates"));
    }

    @Test
    void activeEvidenceRequirementsFollowTheRoutePlanInsteadOfUserText() {
        var plan = new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
                List.of("find_external_outfits"), "", "RECOMMEND_OUTFIT", "SEARCH_EXTERNAL_CANDIDATES",
                Set.of(), List.of(), "EXTERNAL_CANDIDATE", "BOTTOM",
                LlmToolRoutePlanner.Constraints.empty(), List.of(), false, 0.97);
        var missing = guard.evaluate("user-1", "普通对话文本", "已为你找到几套搭配。",
                List.of(), List.of(), plan);

        assertThat(missing.missingEvidence()).contains(
                FashionResponseEvidenceGuard.Requirement.RETRIEVAL_COMPLETED,
                FashionResponseEvidenceGuard.Requirement.SOURCE_MATCHED);

        var completed = guard.evaluate("user-1", "普通对话文本", "检索已经完成。",
                List.of(AiArtifact.transientImage(new byte[]{1}, "候选")),
                List.of(ToolExecutionEvidence.retrievalCompleted("find_external_outfits", "EXTERNAL_CANDIDATE", 2)),
                plan);
        assertThat(completed.requiresRepair()).isFalse();
    }

    @Test
    void failedCrossSourceBoardExplainsMissingImageInsteadOfBlamingSourceChoice() {
        var plan = new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
                List.of("compose_temporary_garment_outfit_board"), "", "OUTFIT_BOARD", "OUTFIT_BOARD",
                Set.of(), List.of(), "CROSS_SOURCE", "UNSPECIFIED",
                LlmToolRoutePlanner.Constraints.empty(), List.of(), true, 0.9);

        var evaluation = guard.evaluate("user-1", "ordinary prompt", "拼接失败。",
                List.of(), List.of(), plan);

        assertThat(evaluation.fallbackText()).contains("没有拿到可展示的真实搭配图片")
                .doesNotContain("没有按你指定的来源完成检索");
    }

    @Test
    void tryOnMayAskForMissingPersonTemplateWithoutClaimingTheOutfitSourceFailed() {
        var plan = new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
                List.of("list_person_tryon_templates"), "", "TRY_ON_TEMPORARY_OUTFIT", "TRY_ON",
                Set.of(), List.of(), "CROSS_SOURCE", "UNSPECIFIED",
                LlmToolRoutePlanner.Constraints.empty(), List.of(), false, 0.9);

        var evaluation = guard.evaluate("user-1", "ordinary button instruction",
                "你还没有保存过可用的试衣模板。请上传一张清晰的全身照，我再把当前搭配换到你身上。",
                List.of(), List.of(), plan);

        assertThat(evaluation.requiresRepair()).isFalse();
        assertThat(evaluation.text()).contains("请上传一张清晰的全身照");
        assertThat(evaluation.requiredEvidence())
                .doesNotContain(FashionResponseEvidenceGuard.Requirement.SOURCE_MATCHED);
    }

    @Test
    void composedTemporaryBoardCountsAsExternalSourceEvidence() {
        var evaluation = guard.evaluate("user-1", "把第四条裤子和上衣拼接成图", "已拼好这两件衣服。",
                List.of(AiArtifact.transientImage(new byte[]{2}, "拼接图")),
                List.of(ToolExecutionEvidence.stateChanged(
                        "compose_temporary_garment_outfit_board", "COMPOSED", 1)),
                externalRoute());

        assertThat(evaluation.requiresRepair()).isFalse();
    }

    @Test
    void composedTemporaryBoardProvesUploadedAndExternalCrossSourcePair() {
        var receipt = List.of(ToolExecutionEvidence.stateChanged(
                "compose_temporary_garment_outfit_board", "COMPOSED", 1));
        String request = "我选第四个，把他和我刚才发的那个上衣拼接一下，看看效果";
        var boardPlan = outfitBoardPlan();
        var completed = guard.evaluate("user-1", request,
                "已把你上传的原始照片和选中的外部候选真实图片并排展示。",
                List.of(AiArtifact.transientImage(new byte[]{2}, "拼接图")), receipt, boardPlan);
        assertThat(completed.requiresRepair()).isFalse();

        var missingImage = guard.evaluate("user-1", request,
                "已把你上传的原始照片和选中的外部候选真实图片并排展示。",
                List.of(), receipt, boardPlan);
        assertThat(missingImage.missingEvidence()).contains(
                FashionResponseEvidenceGuard.Requirement.IMAGE_ATTACHED);
    }

    @Test
    void fourthCandidateBoardUsesExistingSelectionInsteadOfSearchingAgain() {
        String request = "我要第四个，把他和刚才上衣拼接一起看看效果";
        var receipt = List.of(ToolExecutionEvidence.stateChanged(
                "compose_temporary_garment_outfit_board", "COMPOSED", 1));
        var board = AiArtifact.transientImage(new byte[]{3}, "真实单品拼接板");

        var completed = guard.evaluate("user-1", request,
                "已把原始照片和第四个候选并排展示。", List.of(board), receipt);
        assertThat(completed.requiresRepair()).isFalse();
        assertThat(completed.requiredEvidence()).contains(
                FashionResponseEvidenceGuard.Requirement.STATE_CHANGED,
                FashionResponseEvidenceGuard.Requirement.IMAGE_ATTACHED);
        assertThat(completed.requiredEvidence()).doesNotContain(
                FashionResponseEvidenceGuard.Requirement.RETRIEVAL_COMPLETED);

        var missingBoard = guard.evaluate("user-1", request,
                "已把原始照片和第四个候选并排展示。", List.of(), receipt);
        assertThat(missingBoard.missingEvidence()).contains(
                FashionResponseEvidenceGuard.Requirement.IMAGE_ATTACHED);
    }

    private static LlmToolRoutePlanner.Plan externalRoute() {
        return new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
                List.of(), "", "MATCH", "SEARCH", Set.of(), List.of(),
                "EXTERNAL_CANDIDATE", "BOTTOM", LlmToolRoutePlanner.Constraints.empty(),
                List.of(), false, 0.9);
    }

    private static LlmToolRoutePlanner.Plan outfitBoardPlan() {
        return new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
                List.of("compose_temporary_garment_outfit_board"), "", "OUTFIT_BOARD", "OUTFIT_BOARD",
                Set.of(), List.of(), "CROSS_SOURCE", "UNSPECIFIED",
                LlmToolRoutePlanner.Constraints.empty(), List.of(), true, 1.0);
    }

    @Test
    void permitsARealAsyncTaskOnlyWhenStructuredToolEvidenceExists() {
        String result = guard.guard(
                "user-1",
                "生成一张概念穿搭图",
                "图片任务已提交后台执行，任务编号 img_task_1",
                List.of(),
                List.of(ToolExecutionEvidence.taskCreated("generate_image", "PENDING", 1)));

        assertThat(result).contains("任务编号");
    }

    @Test
    void conceptSketchDoesNotRequireWardrobeRetrievalEvidence() {
        FashionResponseEvidenceGuard.Evaluation evaluation = guard.evaluate(
                "user-1",
                "生成一张示意图展示浅色上衣配深色长裤",
                "图片任务已提交后台执行",
                List.of(),
                List.of(ToolExecutionEvidence.taskCreated("generate_image", "PENDING", 1)));

        assertThat(evaluation.requiresRepair()).isFalse();
    }

    @Test
    void honestPhotoExtractionNoHitGetsAUsefulReShootReply() {
        String result = guard.guard(
                "user-1",
                "把图片里的裤子提取到个人橱窗",
                "当前图片里没有识别到可可靠提取的单品，请补拍目标衣物的大部分轮廓。",
                List.of(),
                List.of(ToolExecutionEvidence.imageInspected("analyze_wardrobe_photo")));

        assertThat(result).contains("没有识别到可可靠提取", "补拍")
                .doesNotContain("没有成功提交图片处理");
    }

    @Test
    void weatherOnlyPromptWithNegatedOutfitDoesNotRequireFashionRetrieval() {
        FashionResponseEvidenceGuard.Evaluation evaluation = guard.evaluate(
                "user-1",
                "只查询上海当前天气，不做穿搭",
                "上海当前实况：晴，24℃。",
                List.of(), List.of());

        assertThat(evaluation.requiresRepair()).isFalse();
    }

    @Test
    void rejectsAFabricatedTaskIdentifierWithoutStructuredToolEvidence() {
        String result = guard.guard(
                "user-1",
                "把这两件衣服都提取出来",
                "已提交，任务编号 fake_task_1，正在后台处理中",
                List.of(),
                List.of());

        assertThat(result).contains("没有成功提交图片处理")
                .doesNotContain("fake_task_1");
    }

    @Test
    void turnsARecoveredImageConfirmationWithoutWriteEvidenceIntoAnActionableClarification() {
        FashionResponseEvidenceGuard.Evaluation evaluation = guard.evaluate(
                "user-1",
                "确认把刚才识别出的衣服加入衣橱",
                "已按你的确认，将这件衣服加入衣橱。",
                List.of(AiArtifact.transientImage(new byte[]{1}, "恢复图片")),
                List.of());

        assertThat(evaluation.requiresRepair()).isTrue();
        assertThat(evaluation.missingEvidence())
                .contains(FashionResponseEvidenceGuard.Requirement.STATE_CHANGED);
        assertThat(evaluation.fallbackText())
                .contains("可确认的真实入库回执", "不会直接猜或假装已入库")
                .doesNotContain("已按你的确认");
    }

    @Test
    void allowsARealPendingCutoutReplyWithoutClaimingFinalWardrobeInsertion() {
        FashionResponseEvidenceGuard.Evaluation evaluation = guard.evaluate(
                "user-1",
                "确认把刚才识别出的衣服加入衣橱",
                "已提交衣物草稿任务，草稿完成后等待你确认；当前尚未加入衣橱。",
                List.of(),
                List.of(ToolExecutionEvidence.taskCreated("submit_garment_cutout", "PENDING", 1)));

        assertThat(evaluation.requiresRepair()).isFalse();
    }

    @Test
    void allowsPersistedPendingStatusTextAfterARealCutoutSubmission() {
        FashionResponseEvidenceGuard.Evaluation evaluation = guard.evaluate(
                "user-1",
                "确认把刚才识别出的衣服加入衣橱",
                "数据库真实任务状态：白色衬衫：任务已排队；白色长裤：图片正在后台生成；白色鞋子：任务已排队。",
                List.of(),
                List.of(
                        ToolExecutionEvidence.imageInspected("analyze_wardrobe_photo"),
                        ToolExecutionEvidence.taskCreated("submit_garment_cutout", "PENDING", 3),
                        ToolExecutionEvidence.taskStatusRead("get_garment_cutout_status", "PROCESSING", 3)));

        assertThat(evaluation.requiresRepair()).isFalse();
        assertThat(evaluation.text()).contains("任务已排队", "后台生成");
    }

    @Test
    void blocksImplicitOutfitStatusHallucinationEvenWhenPromptDoesNotNameFashion() {
        String result = guard.guard(
                "user-1",
                "你帮我看看效果",
                "三套出游穿搭的效果图还在生成中，完成后会自动发给你",
                List.of(),
                List.of());

        assertThat(result).contains("没有成功提交图片处理")
                .doesNotContain("还在生成中");
    }

    @Test
    void blocksRankedWardrobeRecommendationWithoutRecommendationEvidence() {
        String result = guard.guard(
                "user-1",
                "假如我出去玩，你推荐哪一套",
                "推荐第1套：灰色短袖上衣 + 藏青色下装",
                List.of(),
                List.of());

        assertThat(result).contains("没能确认合适的真实衣服")
                .doesNotContain("推荐第1套");
    }

    @Test
    void blocksOutfitScoresWithoutAReviewReceipt() {
        FashionResponseEvidenceGuard.Evaluation evaluation = guard.evaluate(
                "user-1",
                "请把刚才三套搭配逐套打分，分别评价正式度、舒适度和颜色协调性",
                "第1套正式度90分，第2套最需要修改。",
                List.of(),
                List.of());

        assertThat(evaluation.requiresRepair()).isTrue();
        assertThat(evaluation.missingEvidence())
                .contains(FashionResponseEvidenceGuard.Requirement.REVIEW_COMPLETED);
        assertThat(evaluation.fallbackText()).contains("真实评审回执");
    }

    @Test
    void permitsOutfitScoresWithAReviewReceipt() {
        FashionResponseEvidenceGuard.Evaluation evaluation = guard.evaluate(
                "user-1",
                "请把刚才三套搭配逐套打分，分别评价正式度、舒适度和颜色协调性",
                "第1套正式度90分，第2套最需要修改。",
                List.of(),
                List.of(ToolExecutionEvidence.reviewCompleted(
                        "review_current_outfits", "DETERMINISTIC_WARDROBE_ATTRIBUTES")));

        assertThat(evaluation.requiresRepair()).isFalse();
    }

    @Test
    void rejectsAnUnverifiedNoResultReply() {
        String result = guard.guard("user-1", "帮我找外部下装", "当前没有符合条件的真实候选", List.of());

        assertThat(result).contains("没能确认合适的真实衣服")
                .doesNotContain("当前没有符合条件");
    }

    @Test
    void removesInventedMarkdownImageLinksEvenWhenRealArtifactsExist() {
        String result = guard.guard(
                "user-1",
                "从我衣柜的上衣找外部下装",
                "这是拼接图：![图片](https://invented.example/fake.png)",
                List.of(AiArtifact.transientImage(new byte[]{1, 2}, "真实拼图")),
                List.of(ToolExecutionEvidence.retrievalCompleted(
                        "recommend_cross_source_companion", "SEMANTIC_VECTOR", 2)));

        assertThat(result).contains("这是拼接图")
                .doesNotContain("invented.example", "![图片]");
    }

    @Test
    void removesContradictoryBackgroundClaimWhenRealBoardIsAlreadyAttached() {
        FashionResponseEvidenceGuard.Evaluation result = guard.evaluate(
                "user-1",
                "从外面给它配条裤子",
                "第1套：灰色短袖加黑色裤子。拼接板正在后台生成中，完成后会自动发给你。",
                List.of(AiArtifact.transientImage(new byte[]{1, 2}, "真实拼图")),
                List.of(ToolExecutionEvidence.retrievalCompleted(
                        "recommend_cross_source_companion", "SEMANTIC_VECTOR", 1)));

        assertThat(result.decision()).isEqualTo(FashionResponseEvidenceGuard.Decision.SANITIZED_RESPONSE);
        assertThat(result.text()).contains("第1套")
                .doesNotContain("后台生成", "完成后会自动发");
    }

    @Test
    void blocksSelectionClaimWhenOnlyRetrievalEvidenceExists() {
        String result = guard.guard(
                "user-1",
                "从我衣柜的上衣找外部下装",
                "已锁定第1套：灰色短袖 + 黑色裤子",
                List.of(AiArtifact.transientImage(new byte[]{1}, "真实拼图")),
                List.of(ToolExecutionEvidence.retrievalCompleted(
                        "recommend_cross_source_companion", "SEMANTIC_VECTOR", 3)));

        assertThat(result).contains("没有成功选中新的衣服或方案")
                .doesNotContain("已锁定第1套");
    }

    @Test
    void permitsSelectionClaimWithStructuredStateEvidence() {
        String result = guard.guard(
                "user-1",
                "第一套",
                "已锁定第1套：灰色短袖 + 黑色裤子",
                List.of(),
                List.of(ToolExecutionEvidence.stateChanged(
                        "select_current_outfit", "SELECTED", 1)));

        assertThat(result).contains("已锁定第1套");
    }

    @Test
    void requiresRetrievalForNaturalSceneOutfitRequests() {
        FashionResponseEvidenceGuard.Evaluation evaluation = guard.evaluate(
                "user-1",
                "我明天去杭州玩，结合天气给我搭一套",
                "建议穿灰色短袖和黑色裤子",
                List.of(),
                List.of());

        assertThat(evaluation.decision())
                .isEqualTo(FashionResponseEvidenceGuard.Decision.REPAIR_REQUIRED);
        assertThat(evaluation.missingEvidence())
                .contains(FashionResponseEvidenceGuard.Requirement.RETRIEVAL_COMPLETED);
        assertThat(evaluation.repairInstruction())
                .contains("RoutePlan")
                .doesNotContain("默认先调用");
    }

    @Test
    void weatherOnlyRequestDoesNotRequireWardrobeRetrievalEvidence() {
        FashionResponseEvidenceGuard.Evaluation evaluation = guard.evaluate(
                "user-1",
                "杭州今天的天气怎么样？只查询天气，不修改衣橱",
                "杭州今天多云，气温适中。",
                List.of(),
                List.of());

        assertThat(evaluation.decision()).isEqualTo(FashionResponseEvidenceGuard.Decision.ALLOW);
        assertThat(evaluation.requiredEvidence())
                .doesNotContain(FashionResponseEvidenceGuard.Requirement.RETRIEVAL_COMPLETED);
    }

    @Test
    void rejectsPersonalWardrobeEvidenceWhenTheUserAskedForPublicReferences() {
        FashionResponseEvidenceGuard.Evaluation evaluation = guard.evaluate(
                "user-1",
                "请给我公共参考穿搭",
                "我从你的衣橱里找到了一套搭配。",
                List.of(),
                List.of(ToolExecutionEvidence.retrievalCompleted(
                        "search_wardrobe", "STRUCTURED_FILTER", 1)),
                routePlan("PUBLIC_REFERENCE"));

        assertThat(evaluation.decision()).isEqualTo(FashionResponseEvidenceGuard.Decision.REPAIR_REQUIRED);
        assertThat(evaluation.missingEvidence())
                .contains(FashionResponseEvidenceGuard.Requirement.SOURCE_MATCHED);
        assertThat(evaluation.repairInstruction()).contains("search_fashion_references");
    }

    private static com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Plan routePlan(String source) {
        return new com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Plan(
                com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Decision.ROUTE,
                List.of(),
                "",
                "SEARCH_PUBLIC_REFERENCE",
                "SEARCH_PUBLIC_REFERENCE",
                java.util.Set.of(),
                List.of(),
                source,
                "UNSPECIFIED",
                com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Constraints.empty(),
                List.of(),
                false,
                1.0);
    }

    @Test
    void acceptsPublicReferenceEvidenceWhenTheRequestedSourceWasActuallyQueried() {
        FashionResponseEvidenceGuard.Evaluation evaluation = guard.evaluate(
                "user-1",
                "请给我公共参考穿搭",
                "这里是公共参考穿搭候选。",
                List.of(),
                List.of(ToolExecutionEvidence.retrievalCompleted(
                        "search_fashion_references", "PUBLIC_REFERENCE", 0)));

        assertThat(evaluation.decision()).isEqualTo(FashionResponseEvidenceGuard.Decision.ALLOW);
        assertThat(evaluation.missingEvidence())
                .doesNotContain(FashionResponseEvidenceGuard.Requirement.SOURCE_MATCHED);
    }

    @Test
    void requiresBothSourcesForACombinedPersonalAndPublicComparison() {
        FashionResponseEvidenceGuard.Evaluation evaluation = guard.evaluate(
                "user-1",
                "比较我的个人衣橱和公共参考中的深色通勤风格，只读",
                "我已分别查询你的衣橱和公共参考。",
                List.of(),
                List.of(
                        ToolExecutionEvidence.retrievalCompleted(
                                "search_wardrobe", "STRUCTURED_FILTER", 2),
                        ToolExecutionEvidence.retrievalCompleted(
                                "search_fashion_references", "PUBLIC_REFERENCE", 3)));

        assertThat(evaluation.decision()).isEqualTo(FashionResponseEvidenceGuard.Decision.ALLOW);
    }

    @Test
    void doesNotDemandRetrievalEvidenceAfterAConfirmedWardrobeAdd() {
        FashionResponseEvidenceGuard.Evaluation evaluation = guard.evaluate(
                "user-1",
                "请把一件藏青色短袖加入我的个人衣橱，手工记录，不需要图片",
                "已加入个人衣橱：藏青色短袖。",
                List.of(),
                List.of(ToolExecutionEvidence.stateChanged("add_wardrobe_item", "SUCCEEDED", 1)));

        assertThat(evaluation.decision()).isEqualTo(FashionResponseEvidenceGuard.Decision.ALLOW);
        assertThat(evaluation.missingEvidence())
                .doesNotContain(FashionResponseEvidenceGuard.Requirement.SOURCE_MATCHED);
    }

    @Test
    void treatsCompletedZeroHitRetrievalAsProofOfAnHonestNoResult() {
        String result = guard.guard(
                "user-1",
                "查一下我衣柜里有没有紫色裤子",
                "当前衣柜没有符合条件的紫色裤子。",
                List.of(),
                List.of(ToolExecutionEvidence.retrievalCompleted(
                        "search_wardrobe", "STRUCTURED_FILTER", 0)));

        assertThat(result).isEqualTo("当前衣柜没有符合条件的紫色裤子。");
    }

    @Test
    void allowsAnHonestZeroHitOutfitResultWithoutAnImageAttachment() {
        FashionResponseEvidenceGuard.Evaluation evaluation = guard.evaluate(
                "user-1",
                "我明天去杭州约会，帮我从自己的衣柜里挑三套真实搭配，先把图片发给我",
                "个人衣橱里暂时没有可用于搭配的上衣或下装图片。你要不要改从外部候选库找真实单品搭配？",
                List.of(),
                List.of(ToolExecutionEvidence.retrievalCompleted(
                        "recommend_outfits_from_wardrobe", "SEMANTIC_VECTOR_AND_RERANK", 0)));

        assertThat(evaluation.decision()).isEqualTo(FashionResponseEvidenceGuard.Decision.ALLOW);
        assertThat(evaluation.missingEvidence())
                .doesNotContain(FashionResponseEvidenceGuard.Requirement.IMAGE_ATTACHED);
        assertThat(evaluation.text()).contains("外部候选库");
    }

    @Test
    void removesMarkdownLinkWithoutDiscardingRealTaskEvidence() {
        FashionResponseEvidenceGuard.Evaluation evaluation = guard.evaluate(
                "user-1",
                "生成一张概念穿搭图",
                "图片任务已提交。![假链接](https://invented.example/image.png)",
                List.of(),
                List.of(ToolExecutionEvidence.taskCreated("generate_image", "PENDING", 1)));

        assertThat(evaluation.decision())
                .isEqualTo(FashionResponseEvidenceGuard.Decision.SANITIZED_LINKS);
        assertThat(evaluation.text()).contains("图片任务已提交")
                .doesNotContain("invented.example", "![假链接]");
    }

    @Test
    void exposesStructuredDecisionForTraceAndRepair() {
        FashionResponseEvidenceGuard.Evaluation evaluation = guard.evaluate(
                "user-1",
                "第一页右下那件",
                "已锁定第1页右下",
                List.of(),
                List.of());

        assertThat(evaluation.requiredEvidence())
                .contains(FashionResponseEvidenceGuard.Requirement.STATE_CHANGED);
        assertThat(evaluation.observedEvidence()).isEmpty();
        assertThat(evaluation.answerRewritten()).isFalse();
        assertThat(evaluation.fallbackText()).contains("没有成功选中新的衣服或方案");
    }

    @Test
    void removesInternalOperationalNarrationWithoutDroppingTheOutfitSummary() {
        FashionResponseEvidenceGuard.Evaluation evaluation = guard.evaluate(
                "user-1",
                "从外面找一套",
                "第1套：白色上衣 + 黑色裤子；召回通道=SEMANTIC_VECTOR。\n完全遵守规则，未调用生图。",
                List.of(AiArtifact.transientImage(new byte[]{1}, "真实拼图")),
                List.of(ToolExecutionEvidence.retrievalCompleted(
                        "find_external_outfits", "SEMANTIC_VECTOR", 1)));

        assertThat(evaluation.decision()).isEqualTo(FashionResponseEvidenceGuard.Decision.SANITIZED_RESPONSE);
        assertThat(evaluation.text()).contains("第1套：白色上衣 + 黑色裤子")
                .doesNotContain("召回通道", "完全遵守规则");
    }
}
