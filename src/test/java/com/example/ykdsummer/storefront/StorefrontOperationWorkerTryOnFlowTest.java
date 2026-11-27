package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.localchat.LocalChatCandidateActionService;
import com.example.ykdsummer.localchat.LocalChatController;
import com.example.ykdsummer.localchat.LocalChatWorkflowActionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class StorefrontOperationWorkerTryOnFlowTest {
    @Test void staleQueuedButtonIsStoppedBeforePhotoActivationOrWorkflowGeneration() throws Exception {
        var turns=mock(StorefrontTurnStore.class);var messages=mock(StorefrontMessageProcessor.class);
        var workflows=mock(LocalChatWorkflowActionService.class);var photos=mock(StorefrontPersonPhotoService.class);
        var contexts=mock(StorefrontActionContextService.class);
        var worker=new StorefrontOperationWorker(turns,messages,workflows,mock(LocalChatCandidateActionService.class),new ObjectMapper());
        worker.setActionContexts(contexts);worker.setPersonPhotos(photos);
        var op=new StorefrontTurnStore.Operation("j","r","WORKFLOW","{\"actionId\":\"TRY_ON\",\"sourceRequestId\":\"old\",\"contextToken\":\"token\",\"confirmHistorical\":true}","u");
        org.mockito.Mockito.doThrow(new IllegalArgumentException("选款刚刚发生了变化")).when(contexts).activate(eq(op),any());
        ReflectionTestUtils.invokeMethod(worker,"executeWorkflow",op);
        org.mockito.Mockito.verifyNoInteractions(workflows,photos);
        verify(turns).completeOperation(eq(op),anyString(),eq(409),any(),any());
    }
    @Test void anchorConfirmationPersistsTheGuidesWorkflowTransitionAndConcreteButtons() throws Exception {
        var turns=mock(StorefrontTurnStore.class);var messages=mock(StorefrontMessageProcessor.class);
        var guide=mock(StorefrontVisualGuideService.class);
        var worker=new StorefrontOperationWorker(turns,messages,mock(LocalChatWorkflowActionService.class),mock(LocalChatCandidateActionService.class),new ObjectMapper());
        ReflectionTestUtils.setField(worker,"visualGuide",guide);
        var op=new StorefrontTurnStore.Operation("j","r","WORKFLOW","{\"actionId\":\"VISUAL_APPROVE|q|1\"}","u");
        var reply=new LocalChatController.MessageView("TEXT","已为照片里的上衣找裤子",List.of());
        var transition=StorefrontTurnStore.WorkflowTransition.clear();
        when(guide.button(op,"VISUAL_APPROVE|q|1")).thenReturn(new StorefrontVisualGuideService.Result(reply,transition));
        when(messages.persistReplyAttachments("j","r",List.of())).thenReturn(List.of());
        ReflectionTestUtils.invokeMethod(worker,"executeWorkflow",op);
        verify(turns).completeOperation(eq(op),anyString(),eq(200),any(),any(),eq(transition));
    }
    @Test void oldPhotoButtonReusesTheNowReadyJourneyPhotoInsteadOfRequestingAnotherUpload() throws Exception {
        var turns=mock(StorefrontTurnStore.class);var messages=mock(StorefrontMessageProcessor.class);
        var workflows=mock(LocalChatWorkflowActionService.class);var photos=mock(StorefrontPersonPhotoService.class);
        var worker=new StorefrontOperationWorker(turns,messages,workflows,mock(LocalChatCandidateActionService.class),new ObjectMapper());
        worker.setPersonPhotos(photos);
        when(photos.ready("j","u")).thenReturn(true);when(photos.activate("j","u")).thenReturn(true);
        when(workflows.execute("u","TRY_ON","r")).thenReturn(new LocalChatWorkflowActionService.Result(true,"已提交",new ILinkReply.Text("正在用本次照片试穿。"),200));
        var op=new StorefrontTurnStore.Operation("j","r","WORKFLOW",new ObjectMapper().writeValueAsString(new StorefrontAgentController.WorkflowPayload("TRY_ON_PHOTO")),"u");
        ReflectionTestUtils.invokeMethod(worker,"executeWorkflow",op);
        verify(photos).activate("j","u");verify(workflows).execute("u","TRY_ON","r");
        var view=org.mockito.ArgumentCaptor.forClass(StorefrontAgentController.WorkflowView.class);
        verify(turns).completeOperation(eq(op),anyString(),eq(200),view.capture(),any(),any());
        assertThat(view.getValue().reply().text()).contains("本次照片试穿").doesNotContain("请上传");
    }
    @Test void postponingTrialReplaysExactCandidatesWithoutClearingOutfitOrRequestingNewSearch() throws Exception {
        var turns=mock(StorefrontTurnStore.class);var workflows=mock(LocalChatWorkflowActionService.class);
        var messages=mock(StorefrontMessageProcessor.class);var outfits=mock(FashionSelectedOutfitStore.class);
        var worker=new StorefrontOperationWorker(turns,messages,workflows,mock(LocalChatCandidateActionService.class),new ObjectMapper());
        worker.setSelectedOutfits(outfits);
        when(workflows.continueBrowsing("user")).thenReturn(new LocalChatWorkflowActionService.Result(true,"原始候选",
            new ILinkReply.ImageBatch(List.of(new byte[]{(byte)0xFF,(byte)0xD8,(byte)0xFF}),"原始候选",List.of("灰裤"),List.of(1),List.of(SelectionAction.externalCompanion("original","pants",1))),200));
        when(messages.persistReplyAttachments(anyString(),anyString(),any())).thenAnswer(i->i.getArgument(2));
        var op=new StorefrontTurnStore.Operation("journey","r","WORKFLOW",new ObjectMapper().writeValueAsString(new StorefrontAgentController.WorkflowPayload("CANCEL_TRY_ON")),"user");
        ReflectionTestUtils.invokeMethod(worker,"executeWorkflow",op);
        var captured=org.mockito.ArgumentCaptor.forClass(StorefrontAgentController.WorkflowView.class);
        verify(turns).completeOperation(eq(op),anyString(),eq(200),captured.capture(),any(),any());
        assertThat(captured.getValue().reply().attachments()).hasSize(1);
        assertThat(captured.getValue().reply().attachments().getFirst().selectionAction().candidateId()).isEqualTo("pants");
        verify(outfits,org.mockito.Mockito.never()).clear(anyString());
        verify(workflows).continueBrowsing("user");
        org.mockito.Mockito.verifyNoMoreInteractions(workflows);
    }
    @Test
    void ambiguousPhotoDirectionPublishesExactFollowupButtonsWithoutRunningARecommendation() throws Exception {
        var turns = mock(StorefrontTurnStore.class);
        var workflows = mock(LocalChatWorkflowActionService.class);
        var messages = mock(StorefrontMessageProcessor.class);
        var own = mock(StorefrontOwnClothesService.class);
        var worker = new StorefrontOperationWorker(turns, messages, workflows,
                mock(LocalChatCandidateActionService.class), new ObjectMapper());
        worker.setOwnClothes(own);
        String direction = "OWN_MATCH|session|DIRECTION_TOP";
        var choices = List.of(new LocalChatCandidateActionService.QuickAction("OWN_MATCH|session|inner", "保留上装 1：白色内搭"),
                new LocalChatCandidateActionService.QuickAction("OWN_MATCH|session|outer", "保留上装 2：蓝色外套"));
        when(own.handles(direction)).thenReturn(true);
        when(own.execute("user", direction, "r")).thenReturn(new LocalChatWorkflowActionService.Result(true,
                "请选择要保留的衣服", new ILinkReply.Text("照片里有不止一件上装。你想保留哪件？"), 200));
        when(own.clarificationActions("user", direction)).thenReturn(choices);
        var op = new StorefrontTurnStore.Operation("journey", "r", "WORKFLOW",
                new ObjectMapper().writeValueAsString(new StorefrontAgentController.WorkflowPayload(direction)), "user");
        ReflectionTestUtils.invokeMethod(worker, "executeWorkflow", op);
        var captured = org.mockito.ArgumentCaptor.forClass(StorefrontAgentController.WorkflowView.class);
        verify(turns).completeOperation(eq(op), anyString(), eq(200), captured.capture(),
                org.mockito.ArgumentMatchers.argThat((StorefrontAgentController.TimelineMessage t) -> t.actions().equals(choices)), any());
        assertThat(captured.getValue().actions()).isEqualTo(choices);
        org.mockito.Mockito.verifyNoInteractions(workflows);
    }

    @Test
    void selectingAnOutfitBeforeItsBoardOnlyOffersBoardActions() throws Exception {
        StorefrontTurnStore turns = mock(StorefrontTurnStore.class);
        LocalChatCandidateActionService candidates = mock(LocalChatCandidateActionService.class);
        FashionSelectedOutfitStore outfits = mock(FashionSelectedOutfitStore.class);
        StorefrontOperationWorker worker = new StorefrontOperationWorker(turns,
                mock(StorefrontMessageProcessor.class), mock(LocalChatWorkflowActionService.class),
                candidates, new ObjectMapper());
        worker.setSelectedOutfits(outfits);

        var action = new SelectionAction("PERSONAL_OUTFIT", "rec-1", "option-1", "", "", 1);
        var option = new FashionSelectedOutfitStore.Option(1, List.of(
                new FashionSelectedOutfitStore.Garment("PERSONAL_WARDROBE", 12, "", "蓝色上衣", "TOP",
                        "TOP", "蓝色", "user", "top-image", 2),
                new FashionSelectedOutfitStore.Garment("PERSONAL_WARDROBE", 28, "", "牛仔裤", "BOTTOM",
                        "BOTTOM", "蓝色", "user", "bottom-image", 3)), "蓝色上衣 + 牛仔裤", "test", List.of());
        when(candidates.select("user", action)).thenReturn(new LocalChatCandidateActionService.Result(
                true, "已选中第 1 套搭配。", List.of()));
        when(outfits.selected("user")).thenReturn(java.util.Optional.of(option));
        when(turns.pendingTryOnPhoto("journey-1")).thenReturn(null);
        var operation = new StorefrontTurnStore.Operation("journey-1", "request-1", "SELECT",
                new ObjectMapper().writeValueAsString(new StorefrontAgentController.SelectPayload(action)), "user");

        ReflectionTestUtils.invokeMethod(worker, "executeSelection", operation);

        var capture = org.mockito.ArgumentCaptor.forClass(StorefrontAgentController.SelectView.class);
        verify(turns).completeOperation(eq(operation), anyString(), eq(200), capture.capture(), any(),
                org.mockito.ArgumentMatchers.argThat(transition ->
                        transition.kind() == StorefrontTurnStore.WorkflowTransitionKind.CLEAR));
        assertThat(capture.getValue().message()).contains("已选中").doesNotContain("上传一张清晰正面全身照");
        assertThat(capture.getValue().nextActions()).extracting(LocalChatCandidateActionService.QuickAction::id)
                .containsExactly("MAKE_BOARD", "BACK_TO_CANDIDATES", "MORE_OPTIONS", "DISLIKE");
    }

    @Test
    void selectingAnAlreadyRenderedOutfitStillLetsTheCustomerChooseToViewItFirst() throws Exception {
        StorefrontTurnStore turns = mock(StorefrontTurnStore.class);
        LocalChatCandidateActionService candidates = mock(LocalChatCandidateActionService.class);
        FashionSelectedOutfitStore outfits = mock(FashionSelectedOutfitStore.class);
        StorefrontOperationWorker worker = new StorefrontOperationWorker(turns,
                mock(StorefrontMessageProcessor.class), mock(LocalChatWorkflowActionService.class),
                candidates, new ObjectMapper());
        worker.setSelectedOutfits(outfits);
        var action = new SelectionAction("PERSONAL_OUTFIT", "rec-1", "option-1", "", "", 1);
        var option = new FashionSelectedOutfitStore.Option(1, List.of(
                new FashionSelectedOutfitStore.Garment("PERSONAL_WARDROBE", 12, "", "蓝色上衣", "TOP",
                        "TOP", "蓝色", "user", "top-image", 2),
                new FashionSelectedOutfitStore.Garment("PERSONAL_WARDROBE", 28, "", "牛仔裤", "BOTTOM",
                        "BOTTOM", "蓝色", "user", "bottom-image", 3)), "蓝色上衣 + 牛仔裤", "test", List.of());
        when(candidates.select("user", action)).thenReturn(new LocalChatCandidateActionService.Result(
                true, "已选中第 1 套搭配。", List.of()));
        when(outfits.selected("user")).thenReturn(java.util.Optional.of(option));
        when(outfits.boardReadyForCurrentSelection("user")).thenReturn(true);
        when(turns.pendingTryOnPhoto("journey-1")).thenReturn(null);
        var operation = new StorefrontTurnStore.Operation("journey-1", "request-1", "SELECT",
                new ObjectMapper().writeValueAsString(new StorefrontAgentController.SelectPayload(action)), "user");

        ReflectionTestUtils.invokeMethod(worker, "executeSelection", operation);

        var capture = org.mockito.ArgumentCaptor.forClass(StorefrontAgentController.SelectView.class);
        String expectedFingerprint = StorefrontTurnStore.fingerprint(FashionSelectedOutfitStore.identityKey(option));
        verify(turns).completeOperation(eq(operation), anyString(), eq(200), capture.capture(), any(),
                org.mockito.ArgumentMatchers.argThat(transition ->
                        transition.kind() == StorefrontTurnStore.WorkflowTransitionKind.CLEAR));
        assertThat(capture.getValue().message()).contains("已选中").doesNotContain("上传", "全身照");
        assertThat(capture.getValue().nextActions()).extracting(LocalChatCandidateActionService.QuickAction::id)
                .contains("MAKE_BOARD", "DISLIKE").doesNotContain("TRY_ON", "TRY_ON_PHOTO");
    }

    @Test
    void generatedTemporaryBoardOffersTryOnBackNewBatchAndSessionFeedback() throws Exception {
        StorefrontTurnStore turns = mock(StorefrontTurnStore.class);
        LocalChatWorkflowActionService workflows = mock(LocalChatWorkflowActionService.class);
        TemporaryGarmentReferenceStore references = mock(TemporaryGarmentReferenceStore.class);
        LocalImageAssetStore images = mock(LocalImageAssetStore.class);
        StorefrontMessageProcessor messages = mock(StorefrontMessageProcessor.class);
        when(messages.persistReplyAttachments(anyString(), anyString(), any()))
                .thenAnswer(invocation -> invocation.getArgument(2));
        StorefrontOperationWorker worker = new StorefrontOperationWorker(turns,
                messages, workflows,
                mock(LocalChatCandidateActionService.class), new ObjectMapper());
        worker.setTemporaryReferences(references);
        worker.setImageAssets(images);
        when(references.selectedOutfitIdentity("user", images)).thenReturn(java.util.Optional.of("outfit-v1"));
        when(references.boardReadyForCurrentSelection("user", images)).thenReturn(true);
        when(workflows.execute("user", "MAKE_BOARD", "request-2")).thenReturn(
                new LocalChatWorkflowActionService.Result(true, "搭配图已生成",
                        new ILinkReply.Image(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF}), 200));
        var operation = new StorefrontTurnStore.Operation("journey-1", "request-2", "WORKFLOW",
                new ObjectMapper().writeValueAsString(new StorefrontAgentController.WorkflowPayload("MAKE_BOARD")),
                "user");

        ReflectionTestUtils.invokeMethod(worker, "executeWorkflow", operation);

        var capture = org.mockito.ArgumentCaptor.forClass(StorefrontAgentController.WorkflowView.class);
        verify(turns).completeOperation(eq(operation), anyString(), eq(200), capture.capture(), any(), any());
        assertThat(capture.getValue().reply().attachments()).hasSize(1);
        assertThat(capture.getValue().actions()).extracting(LocalChatCandidateActionService.QuickAction::id)
                .containsExactly("TRY_ON_PHOTO", "CANCEL_TRY_ON", "BACK_TO_CANDIDATES", "PREVIOUS_BATCH",
                        "MORE_OPTIONS", "DISLIKE");
        assertThat(capture.getValue().reply().text()).contains("要不要看看这套穿在你身上的效果", "全身照", "接着");
        verify(turns).completeOperation(eq(operation), anyString(), eq(200), any(), any(),
                org.mockito.ArgumentMatchers.argThat(transition ->
                                transition.kind() == StorefrontTurnStore.WorkflowTransitionKind.AWAIT_TRY_ON_PHOTO
                                && transition.actionCode().equals("TRY_ON_TEMPORARY_OUTFIT")
                                && transition.outfitFingerprint().equals(StorefrontTurnStore.fingerprint("outfit-v1"))));
    }
}
