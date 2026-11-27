package com.example.ykdsummer.fashion.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FashionSelectedOutfitCommandHandlerTest {
    private FashionSelectedOutfitStore selections;
    private FashionSelectedOutfitTools outfitTools;
    private FashionSelectedOutfitTryOnTools tryOnTools;
    private FashionSelectedOutfitCommandHandler handler;

    @BeforeEach
    void setUp() {
        selections = new FashionSelectedOutfitStore();
        outfitTools = mock(FashionSelectedOutfitTools.class);
        tryOnTools = mock(FashionSelectedOutfitTryOnTools.class);
        handler = new FashionSelectedOutfitCommandHandler(
                selections, outfitTools, tryOnTools, new ToolArtifactCollector());
    }

    @Test
    void executesExplicitSelectionWithoutAskingTheModelToClaimState() {
        open("user-1");
        when(outfitTools.selectCurrentOutfit(1)).thenReturn("已锁定第一套");

        var answer = handler.handle("user-1", "第一套不错，选择第一套").orElseThrow();

        assertThat(answer.text()).isEqualTo("已锁定第一套");
        verify(outfitTools).selectCurrentOutfit(1);
        verifyNoInteractions(tryOnTools);
    }

    @Test
    void treatsBareFirstOutfitAsAnExplicitSelection() {
        open("user-1");
        when(outfitTools.selectCurrentOutfit(1)).thenReturn("已锁定第一套");

        var answer = handler.handle("user-1", "第一套").orElseThrow();

        assertThat(answer.text()).isEqualTo("已锁定第一套");
        verify(outfitTools).selectCurrentOutfit(1);
        verifyNoInteractions(tryOnTools);
    }

    @Test
    void explicitNoTryOnInstructionCannotBeMisreadByTheDeterministicShortcut() {
        open("user-1");
        when(outfitTools.selectCurrentOutfit(1)).thenReturn("已锁定第一套");

        var answer = handler.handle("user-1",
                "我选第一套，先确认这套搭配，但暂时不要生成真人换装图。").orElseThrow();

        assertThat(answer.text()).isEqualTo("已锁定第一套");
        verify(outfitTools).selectCurrentOutfit(1);
        verifyNoInteractions(tryOnTools);
    }

    @Test
    void understandsNaturalGroupImageRequestAsTheCurrentOutfitBoard() {
        open("user-1");
        when(outfitTools.showSelectedOutfitBoard(null)).thenReturn("已发送当前五套组图");

        var answer = handler.handle("user-1", "把这五套做成一张组图").orElseThrow();

        assertThat(answer.text()).isEqualTo("已发送当前五套组图");
        verify(outfitTools).showSelectedOutfitBoard(null);
        verifyNoInteractions(tryOnTools);
    }

    @Test
    void copiesASlotFromAnotherReturnedOutfitIntoTheTargetBoard() {
        open("user-1");
        when(outfitTools.showSwappedOutfitBoard(2, 4, "TOP"))
                .thenReturn("已把第4套的上衣替换到第2套并发送新组图");

        var answer = handler.handle("user-1",
                "刚才五套里选第2套，只把上衣换成第4套的上衣，先生成新的组图，不要生成真人换装图。")
                .orElseThrow();

        assertThat(answer.text()).contains("第4套", "第2套", "新组图");
        verify(outfitTools).showSwappedOutfitBoard(2, 4, "TOP");
        verifyNoInteractions(tryOnTools);
    }

    @Test
    void treatsBoardSlotSwapAsDeterministicEvenWhenThePreviousTurnHadImages() {
        assertThat(FashionSelectedOutfitCommandHandler.isDeterministicFollowUp(
                "刚才五套里选第2套，只把上衣换成第4套的上衣，先生成新的组图，不要生成真人换装图。"))
                .isTrue();
    }

    @Test
    void retriesFailedSelectedOutfitThroughTheDedicatedWorkflow() {
        open("user-1");
        when(tryOnTools.retryFailedSelectedOutfit()).thenReturn(Optional.of("已按当前整套重新提交换装任务"));

        var answer = handler.handle("user-1", "重试刚才的换装，还是用第1套").orElseThrow();

        assertThat(answer.text()).isEqualTo("已按当前整套重新提交换装任务");
        verify(tryOnTools).retryFailedSelectedOutfit();
        verify(tryOnTools, org.mockito.Mockito.never()).virtualTryOnSelectedOutfit();
        verifyNoInteractions(outfitTools);
    }

    @Test
    void treatsRetryOfTheLastImageAsTheDedicatedSelectedOutfitRetry() {
        open("user-1");
        when(tryOnTools.retryFailedSelectedOutfit()).thenReturn(Optional.of("已按当前整套重新提交换装任务"));

        var answer = handler.handle("user-1", "重试刚才的图片").orElseThrow();

        assertThat(answer.text()).isEqualTo("已按当前整套重新提交换装任务");
        verify(tryOnTools).retryFailedSelectedOutfit();
        verifyNoInteractions(outfitTools);
    }

    @Test
    void treatsRetryOfTheLastPhotoAsTheDedicatedSelectedOutfitRetry() {
        open("user-1");
        when(tryOnTools.retryFailedSelectedOutfit()).thenReturn(Optional.of("已按当前整套重新提交换装任务"));

        var answer = handler.handle("user-1", "重试刚才的照片").orElseThrow();

        assertThat(answer.text()).isEqualTo("已按当前整套重新提交换装任务");
        verify(tryOnTools).retryFailedSelectedOutfit();
        verifyNoInteractions(outfitTools);
    }

    @Test
    void treatsBareNumericReplyAsAnExplicitSelection() {
        open("user-1");
        when(outfitTools.selectCurrentOutfit(1)).thenReturn("已锁定第一套");

        var answer = handler.handle("user-1", "1").orElseThrow();

        assertThat(answer.text()).isEqualTo("已锁定第一套");
        verify(outfitTools).selectCurrentOutfit(1);
        verifyNoInteractions(tryOnTools);
    }

    @Test
    void selectsRequestedRankThenSubmitsExactOutfitTryOn() {
        open("user-1");
        when(outfitTools.selectCurrentOutfit(2)).thenReturn("已锁定第二套");
        when(tryOnTools.virtualTryOnSelectedOutfit()).thenReturn("已提交整套换装任务");

        var answer = handler.handle("user-1", "把第二套穿到我身上").orElseThrow();

        assertThat(answer.text()).contains("已锁定第二套", "已提交整套换装任务");
        verify(outfitTools).selectCurrentOutfit(2);
        verify(tryOnTools).virtualTryOnSelectedOutfit();
    }

    @Test
    void recognizesSavedRealModelImageWordingForWholeOutfitTryOn() {
        open("user-1");
        when(tryOnTools.virtualTryOnSelectedOutfit()).thenReturn("已提交整套换装任务");

        var answer = handler.handle("user-1", "把刚才选中的整套穿到我保存的真人模特图上").orElseThrow();

        assertThat(answer.text()).isEqualTo("已提交整套换装任务");
        verify(tryOnTools).virtualTryOnSelectedOutfit();
    }

    @Test
    void selectsTheTargetRankWhenEarlierSentenceMentionsAnotherRank() {
        open("user-1");
        when(outfitTools.selectCurrentOutfit(2)).thenReturn("已锁定第二套");
        when(tryOnTools.virtualTryOnSelectedOutfit()).thenReturn("已提交整套换装任务");

        var answer = handler.handle("user-1", "第1套审核没有通过，我改选第2套穿到我身上").orElseThrow();

        assertThat(answer.text()).contains("已锁定第二套", "已提交整套换装任务");
        verify(outfitTools).selectCurrentOutfit(2);
        verify(tryOnTools).virtualTryOnSelectedOutfit();
    }

    @Test
    void leavesUnrelatedTurnsAndUsersWithoutRecommendationToTheAgent() {
        open("user-1");

        assertThat(handler.handle("user-1", "杭州有什么好玩的")).isEmpty();
        assertThat(handler.handle("user-2", "选择第一套")).isEmpty();
        verifyNoInteractions(outfitTools, tryOnTools);
    }

    @Test
    void completedTryOnQuestionReadsStatusInsteadOfSubmittingAgain() {
        open("user-1");
        when(tryOnTools.checkSelectedOutfitTryOnStatus()).thenReturn("换装已完成");

        var answer = handler.handle("user-1", "整套试穿完成了吗？").orElseThrow();

        assertThat(answer.text()).isEqualTo("换装已完成");
        verify(tryOnTools).checkSelectedOutfitTryOnStatus();
        verifyNoInteractions(outfitTools);
    }

    @Test
    void naturalTryOnResultQuestionReadsStatusInsteadOfSubmittingAgain() {
        open("user-1");
        when(tryOnTools.checkSelectedOutfitTryOnStatus()).thenReturn("图片服务暂时不可用");

        var answer = handler.handle("user-1", "刚才那套换装结果怎么样？").orElseThrow();

        assertThat(answer.text()).isEqualTo("图片服务暂时不可用");
        verify(tryOnTools).checkSelectedOutfitTryOnStatus();
        verifyNoInteractions(outfitTools);
    }

    @Test
    void supportsSelectingTheTenthReturnedOutfit() {
        openTen("user-1");
        when(outfitTools.selectCurrentOutfit(10)).thenReturn("已锁定第十套");

        var answer = handler.handle("user-1", "10").orElseThrow();

        assertThat(answer.text()).isEqualTo("已锁定第十套");
        verify(outfitTools).selectCurrentOutfit(10);
        verifyNoInteractions(tryOnTools);
    }

    @Test
    void leavesReplacementRequestsForRetrievalRouting() {
        open("user-1");

        assertThat(handler.handle("user-1", "换一套试试")).isEmpty();
        assertThat(handler.handle("user-1", "再给我换一条裤子")).isEmpty();
        verifyNoInteractions(outfitTools, tryOnTools);
    }

    @Test
    void leavesExplicitSourceRequestsForRetrievalRoutingEvenWhenTheyMentionBoards() {
        open("user-1");

        assertThat(handler.handle("user-1", "不要我的衣柜，找外部候选，先给我看真实拼图")).isEmpty();
        verifyNoInteractions(outfitTools, tryOnTools);
    }

    private void open(String userId) {
        var top = new FashionSelectedOutfitStore.Garment(
                "EXTERNAL_CANDIDATE", 0, "ext-top", "白色上衣", "TOP", "TOP",
                "WHITE", "public", "top-image", 1);
        var bottom = new FashionSelectedOutfitStore.Garment(
                "PERSONAL_WARDROBE", 9, "", "黑色长裤", "BOTTOM", "BOTTOM",
                "BLACK", userId, "bottom-image", 1);
        selections.open(userId, "rec-1", "CROSS_SOURCE", List.of(
                new FashionSelectedOutfitStore.Option(
                        1, List.of(top, bottom), "白色上衣 + 黑色长裤", "SEMANTIC_VECTOR", List.of()),
                new FashionSelectedOutfitStore.Option(
                        2, List.of(top, bottom), "白色上衣 + 黑色长裤", "SEMANTIC_VECTOR", List.of())));
    }

    private void openTen(String userId) {
        var options = java.util.stream.IntStream.rangeClosed(1, 10).mapToObj(rank -> {
            var top = new FashionSelectedOutfitStore.Garment(
                    "EXTERNAL_CANDIDATE", 0, "ext-top-" + rank, "白色上衣" + rank, "TOP", "TOP",
                    "WHITE", "public", "top-image-" + rank, 1);
            var bottom = new FashionSelectedOutfitStore.Garment(
                    "PERSONAL_WARDROBE", rank, "", "黑色长裤" + rank, "BOTTOM", "BOTTOM",
                    "BLACK", userId, "bottom-image-" + rank, 1);
            return new FashionSelectedOutfitStore.Option(
                    rank, List.of(top, bottom), "方案" + rank, "SEMANTIC_VECTOR", List.of());
        }).toList();
        selections.open(userId, "rec-10", "CROSS_SOURCE", options);
    }
}
