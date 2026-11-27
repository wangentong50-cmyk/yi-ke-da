package com.example.ykdsummer.localchat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;

import com.example.ykdsummer.bot.service.ILinkReply;
import java.util.List;
import org.junit.jupiter.api.Test;

class LocalChatWorkflowActionServiceTest {
    @Test
    void verifiedPhotoPageCanRefreshBeforeACompanionIsSelected() {
        var candidates = mock(LocalChatCandidateActionService.class);
        var ingress = mock(LocalChatIngressService.class);
        when(candidates.hasCurrentTemporaryBatch("storefront:guest")).thenReturn(true);
        when(ingress.submit(eq("storefront:guest"), contains("重新检索六件"), eq(List.of()), eq("refresh")))
                .thenReturn(new ILinkReply.Text("给你换一批。"));
        var service = new LocalChatWorkflowActionService(candidates, ingress);

        assertThat(service.execute("storefront:guest", "MORE_OPTIONS", "refresh").accepted()).isTrue();
        // A page is sufficient for browsing, but never substitutes for an exact selected outfit.
        assertThat(service.execute("storefront:guest", "MAKE_BOARD", "board").statusCode()).isEqualTo(409);
        assertThat(service.execute("storefront:guest", "TRY_ON", "try-on").statusCode()).isEqualTo(409);
        verify(ingress).submit(eq("storefront:guest"), contains("重新检索六件"), eq(List.of()), eq("refresh"));
    }

    @Test
    void missingOrExpiredPhotoPageCannotRefreshWithoutASelection() {
        var candidates = mock(LocalChatCandidateActionService.class);
        var ingress = mock(LocalChatIngressService.class);
        var result = new LocalChatWorkflowActionService(candidates, ingress)
                .execute("storefront:guest", "MORE_OPTIONS", "refresh");
        assertThat(result.statusCode()).isEqualTo(409);
        org.mockito.Mockito.verifyNoInteractions(ingress);
    }

    @Test void confirmedCatalogPairDoesNotLetTheModelPickAnotherRank() {
        var candidates=mock(LocalChatCandidateActionService.class);var ingress=mock(LocalChatIngressService.class);
        var boards=mock(com.example.ykdsummer.storefront.StorefrontCatalogBoardService.class);
        when(candidates.hasSelectedCandidate("storefront:guest")).thenReturn(true);
        when(boards.supports("storefront:guest")).thenReturn(true);
        var expected=new LocalChatWorkflowActionService.Result(true,"完成",new ILinkReply.Image(new byte[]{1}),200);
        when(boards.compose("storefront:guest")).thenReturn(expected);
        var service=new LocalChatWorkflowActionService(candidates,ingress);service.setCatalogBoards(boards);
        assertThat(service.execute("storefront:guest","MAKE_BOARD","r")).isSameAs(expected);
        org.mockito.Mockito.verifyNoInteractions(ingress);
    }
    @Test
    void noNextPageDoesNotCallAnUnexpiredPhotoExpiredOrClearTheSelectedOutfit() {
        var candidates=mock(LocalChatCandidateActionService.class);
        var ingress=mock(LocalChatIngressService.class);
        when(candidates.hasCurrentTemporaryBatch("storefront:guest")).thenReturn(true);
        var result=new LocalChatWorkflowActionService(candidates,ingress)
                .execute("storefront:guest","NEXT_BATCH");
        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(result.accepted()).isFalse();
        assertThat(result.message()).contains("最后一批", "换一批").doesNotContain("过期");
        org.mockito.Mockito.verifyNoInteractions(ingress);
    }
    @Test
    void confirmedTemporaryPairUsesTheVerifiedComposerWithoutAnotherLlmPlan() {
        var candidates = mock(LocalChatCandidateActionService.class);
        var ingress = mock(LocalChatIngressService.class);
        var boards = mock(com.example.ykdsummer.storefront.StorefrontTemporaryBoardService.class);
        when(candidates.hasSelectedCandidate("storefront:guest")).thenReturn(true);
        when(boards.supports("storefront:guest")).thenReturn(true);
        var expected = new LocalChatWorkflowActionService.Result(true, "完成",
                new ILinkReply.Image(new byte[]{1, 2, 3}), 200);
        when(boards.compose("storefront:guest")).thenReturn(expected);
        var service = new LocalChatWorkflowActionService(candidates, ingress);
        service.setTemporaryBoards(boards);

        assertThat(service.execute("storefront:guest", "MAKE_BOARD", "r")).isSameAs(expected);
        org.mockito.Mockito.verifyNoInteractions(ingress);
        verify(boards).compose("storefront:guest");
    }

    @Test
    void workflowTimelineLabelsNeverExposeProtocolActionIds() {
        assertThat(LocalChatWorkflowActionService.displayLabel("FIND_COMPANION")).isEqualTo("找互补单品");
        assertThat(LocalChatWorkflowActionService.displayLabel("MAKE_BOARD")).isEqualTo("看搭配效果");
        assertThat(LocalChatWorkflowActionService.displayLabel("看搭配效果")).isEqualTo("看搭配效果");
        assertThat(LocalChatWorkflowActionService.displayLabel("UNRECOGNIZED_INTERNAL_ACTION"))
                .isEqualTo("继续");
    }

    @Test
    void executesAnExplicitWorkflowActionOnlyAfterAValidCandidateWasSelected() {
        LocalChatCandidateActionService candidates = mock(LocalChatCandidateActionService.class);
        LocalChatIngressService ingress = mock(LocalChatIngressService.class);
        when(candidates.hasSelectedCandidate("local-web:guest")).thenReturn(true);
        when(ingress.submit(eq("local-web:guest"), contains("点击试穿"), eq(List.of())))
                .thenReturn(new ILinkReply.Text("正在检查试穿所需的人物照片。"));
        LocalChatWorkflowActionService service = new LocalChatWorkflowActionService(candidates, ingress);

        LocalChatWorkflowActionService.Result result = service.execute("local-web:guest", "TRY_ON");

        assertThat(result.accepted()).isTrue();
        assertThat(result.reply()).isInstanceOf(ILinkReply.Text.class);
        verify(ingress).submit(eq("local-web:guest"), contains("点击试穿"), eq(List.of()));
    }

    @Test
    void rejectsMissingSelectionAndUnknownActionsWithoutCallingTheAgent() {
        LocalChatCandidateActionService candidates = mock(LocalChatCandidateActionService.class);
        LocalChatIngressService ingress = mock(LocalChatIngressService.class);
        when(candidates.hasSelectedCandidate("local-web:guest")).thenReturn(false);
        LocalChatWorkflowActionService service = new LocalChatWorkflowActionService(candidates, ingress);

        assertThat(service.execute("local-web:guest", "MAKE_BOARD").accepted()).isFalse();
        assertThat(service.execute("local-web:guest", "arbitrary-text").accepted()).isFalse();
        verify(ingress, never()).submit(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyList());
    }

    @Test
    void temporaryTryOnIsRejectedUntilItsMatchingBoardIsReady() {
        LocalChatCandidateActionService candidates = mock(LocalChatCandidateActionService.class);
        LocalChatIngressService ingress = mock(LocalChatIngressService.class);
        when(candidates.hasSelectedCandidate("local-web:guest")).thenReturn(true);
        when(candidates.selectedTemporaryOutfit("local-web:guest")).thenReturn(true);
        when(candidates.selectedTemporaryBoardReady("local-web:guest")).thenReturn(false);
        LocalChatWorkflowActionService service = new LocalChatWorkflowActionService(candidates, ingress);

        var result = service.execute("local-web:guest", "TRY_ON");

        assertThat(result.accepted()).isFalse();
        assertThat(result.statusCode()).isEqualTo(409);
        assertThat(result.message()).contains("先生成并查看");
        verify(ingress, never()).submit(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyList());
    }

    @Test
    void temporaryDislikeIsSavedToTheSessionAndNeverToLongTermPreferenceCapture() {
        LocalChatCandidateActionService candidates = mock(LocalChatCandidateActionService.class);
        LocalChatIngressService ingress = mock(LocalChatIngressService.class);
        LocalChatPreferenceCaptureService preferences = mock(LocalChatPreferenceCaptureService.class);
        when(candidates.hasSelectedCandidate("local-web:guest")).thenReturn(true);
        when(candidates.selectedTemporaryOutfit("local-web:guest")).thenReturn(true);
        when(candidates.recordTemporarySessionDislike("local-web:guest")).thenReturn(true);
        LocalChatWorkflowActionService service = new LocalChatWorkflowActionService(candidates, ingress, preferences);

        var result = service.execute("local-web:guest", "DISLIKE");

        assertThat(result.accepted()).isTrue();
        assertThat(((ILinkReply.Text) result.reply()).value()).contains("本轮对话", "不会写入长期偏好");
        verify(candidates).recordTemporarySessionDislike("local-web:guest");
        verify(preferences, never()).recordSelectedExternalCandidate(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString());
        verify(ingress, never()).submit(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyList());
    }

    @Test
    void externalDislikeIsConversationOnlyAndDoesNotWriteLongTermPreferences() {
        LocalChatCandidateActionService candidates = mock(LocalChatCandidateActionService.class);
        LocalChatIngressService ingress = mock(LocalChatIngressService.class);
        LocalChatPreferenceCaptureService preferences = mock(LocalChatPreferenceCaptureService.class);
        when(candidates.hasSelectedCandidate("local-web:guest")).thenReturn(true);
        LocalChatWorkflowActionService service = new LocalChatWorkflowActionService(candidates, ingress, preferences);

        var result = service.execute("local-web:guest", "DISLIKE");

        assertThat(result.accepted()).isTrue();
        assertThat(((ILinkReply.Text) result.reply()).value()).contains("本轮对话", "不会写入长期偏好");
        verify(preferences, never()).recordSelectedExternalCandidate(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString());
        verify(ingress, never()).submit(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyList());
    }

    @Test
    void previousBatchIsReplayedDirectlyWithoutAskingTheAgentToRecreateIt() {
        LocalChatCandidateActionService candidates = mock(LocalChatCandidateActionService.class);
        LocalChatIngressService ingress = mock(LocalChatIngressService.class);
        ILinkReply.ImageBatch previousPage = new ILinkReply.ImageBatch(List.of(new byte[]{1}), "上一批",
                List.of("米色直筒裤"), List.of(1), List.of());
        when(candidates.hasSelectedCandidate("local-web:guest")).thenReturn(true);
        when(candidates.restorePreviousTemporaryCandidates("local-web:guest"))
                .thenReturn(java.util.Optional.of(previousPage));
        LocalChatWorkflowActionService service = new LocalChatWorkflowActionService(candidates, ingress);

        var result = service.execute("local-web:guest", "PREVIOUS_BATCH");

        assertThat(result.accepted()).isTrue();
        assertThat(result.reply()).isSameAs(previousPage);
        verify(candidates).restorePreviousTemporaryCandidates("local-web:guest");
        verify(ingress, never()).submit(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyList());
    }

    @Test
    void persistsClickedLikeFeedbackBeforeSendingTheActionThroughTheAgent() {
        LocalChatCandidateActionService candidates = mock(LocalChatCandidateActionService.class);
        LocalChatIngressService ingress = mock(LocalChatIngressService.class);
        LocalChatPreferenceCaptureService preferences = mock(LocalChatPreferenceCaptureService.class);
        when(candidates.hasSelectedCandidate("local-web:guest")).thenReturn(true);
        when(preferences.recordSelectedExternalCandidate("local-web:guest", "POSITIVE"))
                .thenReturn(new LocalChatPreferenceCaptureService.CaptureResult(true, 3, "黑色牛仔裤", ""));
        when(ingress.submit(eq("local-web:guest"), contains("低权重长期偏好"), eq(List.of())))
                .thenReturn(new ILinkReply.Text("已记录这次喜欢。"));
        LocalChatWorkflowActionService service =
                new LocalChatWorkflowActionService(candidates, ingress, preferences);

        var result = service.execute("local-web:guest", " LIKE ");

        assertThat(result.accepted()).isTrue();
        verify(preferences).recordSelectedExternalCandidate("local-web:guest", "POSITIVE");
        verify(ingress).submit(eq("local-web:guest"), contains("低权重长期偏好"), eq(List.of()));
    }

    @Test
    void carriesSessionOnlyDislikeContextIntoTheNextBatchPlanner() {
        LocalChatCandidateActionService candidates = mock(LocalChatCandidateActionService.class);
        LocalChatIngressService ingress = mock(LocalChatIngressService.class);
        when(candidates.hasSelectedCandidate("local-web:guest")).thenReturn(true);
        when(ingress.submit(eq("local-web:guest"), contains("本轮用户刚点过不喜欢"), eq(List.of()), eq("next-batch")))
                .thenReturn(new ILinkReply.Text("给你换一批。"));
        LocalChatWorkflowActionService service = new LocalChatWorkflowActionService(candidates, ingress);

        var result = service.execute("local-web:guest", "MORE_OPTIONS", "next-batch",
                "[可信门店本轮反馈：本轮用户刚点过不喜欢；不写入长期偏好。]");

        assertThat(result.accepted()).isTrue();
        verify(ingress).submit(eq("local-web:guest"), contains("本轮用户刚点过不喜欢"), eq(List.of()),
                eq("next-batch"));
    }
}
