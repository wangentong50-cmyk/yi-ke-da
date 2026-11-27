package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.localchat.LocalChatController;
import com.example.ykdsummer.localchat.LocalChatIngressService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import java.util.List;
import org.junit.jupiter.api.Test;

class StorefrontMessageProcessorTryOnFlowTest {
    @Test void reuseOwnPhotoNeverInheritsPendingFittingWorkflow() {
        var turns=mock(StorefrontTurnStore.class);var assets=mock(LocalImageAssetStore.class);
        when(turns.enqueue(anyString(),anyString(),eq("MESSAGE"),anyString(),any(),any())).thenReturn(new StorefrontTurnStore.OperationSnapshot("r","QUEUED",202,null));
        var photo=new LocalImageAssetStore.StoredImage("photo",1,null,"","",java.time.Instant.now(),"image/png","uploaded","");
        when(assets.saveIncomingIdempotent(anyString(),anyString(),any(),anyString(),anyString())).thenReturn(photo);
        when(turns.pendingTryOnPhoto("journey")).thenReturn(new StorefrontTurnStore.PendingWorkflow("TRY_ON_SINGLE","old-request","old-item"));
        var processor=new StorefrontMessageProcessor(mock(LocalChatIngressService.class),assets,turns,new ObjectMapper());
        processor.enqueue("journey","guest","00000000-0000-0000-0000-000000000001","",StorefrontScenario.MY_CLOTHES,
            List.of(new com.example.ykdsummer.ai.model.AiImage("image/png",new byte[]{1},com.example.ykdsummer.ai.model.AiImage.Detail.AUTO)));
        var saved=org.mockito.ArgumentCaptor.forClass(Object.class);verify(turns).enqueue(eq("journey"),anyString(),eq("MESSAGE"),anyString(),saved.capture(),any());
        var p=(StorefrontMessageProcessor.MessagePayload)saved.getValue();assertThat(p.workflowAction()).isEmpty();assertThat(p.scenarioId()).isEqualTo("MY_CLOTHES");
        var legacy=new StorefrontMessageProcessor.MessagePayload("","MY_CLOTHES",List.of(),"TRY_ON_SINGLE","old","old");
        assertThat(legacy.workflowAction()).isEmpty();assertThat(StorefrontMessageProcessor.tryOnPhotoContinuationEligible(legacy)).isFalse();
    }
    @Test void conflictingPhotoPurposesAreRejectedBeforeSavingImages() {
        var assets=mock(LocalImageAssetStore.class);var processor=new StorefrontMessageProcessor(mock(LocalChatIngressService.class),assets,mock(StorefrontTurnStore.class),new ObjectMapper());
        org.assertj.core.api.Assertions.assertThatThrownBy(()->processor.enqueue("j","u","r","",StorefrontScenario.MY_CLOTHES,List.of(),StorefrontPhotoPurpose.TRY_ON)).isInstanceOf(IllegalArgumentException.class);
        org.mockito.Mockito.verifyNoInteractions(assets);
    }
    @Test
    void ordinaryPhotoUploadOffersVerifiedClothingChoicesWithoutRepeatingTheVisionDescription() throws Exception {
        var turns = mock(StorefrontTurnStore.class);
        var ingress = mock(LocalChatIngressService.class);
        var assets = mock(LocalImageAssetStore.class);
        var ownClothes = mock(StorefrontOwnClothesService.class);
        var stored = new LocalImageAssetStore.StoredImage("photo", 1, null, "", "",
                java.time.Instant.now(), "image/png", "USER_UPLOAD", "");
        when(assets.find("storefront-timeline:journey", "photo", 1)).thenReturn(java.util.Optional.of(stored));
        when(assets.readBytes(stored)).thenReturn(png());
        when(ingress.submit(eq("guest"), contains("用我的衣服搭配"), any(), eq("photo-request")))
                .thenReturn(new ILinkReply.Text("人物穿着条纹上衣、蓝色裤子，背景还有许多家具。这是一段多余的完整画面描述。"));
        var choices = List.of(new com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction(
                "OWN_MATCH|exact-session|exact-top", "推荐下装（保留上装）"));
        when(ownClothes.choices(eq("guest"), any())).thenReturn(choices);
        var processor = new StorefrontMessageProcessor(ingress, assets, turns, new ObjectMapper());
        processor.setOwnClothes(ownClothes);
        var payload = new StorefrontMessageProcessor.MessagePayload("", null,
                List.of(new StorefrontMessageProcessor.ImageRef("photo", 1, "image/png")));
        var operation = new StorefrontTurnStore.Operation("journey", "photo-request", "MESSAGE",
                new ObjectMapper().writeValueAsString(payload), "guest");

        processor.execute(operation, "worker");

        var response = org.mockito.ArgumentCaptor.forClass(LocalChatController.MessageView.class);
        verify(turns).completeOperation(eq(operation), anyString(), eq(200), response.capture(), any(), any());
        assertThat(response.getValue().text()).contains("搭配上装还是下装", "搭配图")
                .doesNotContain("背景", "完整画面描述");
        assertThat(response.getValue().actions()).isEqualTo(choices);
    }

    @Test
    void photoGuideDefaultNeverOverridesExplicitTextOrAPersistedTryOnContinuation() {
        var photo = List.of(new StorefrontMessageProcessor.ImageRef("photo", 1, "image/png"));
        assertThat(StorefrontMessageProcessor.effectiveScenario(
                new StorefrontMessageProcessor.MessagePayload("", null, photo))).isEqualTo(StorefrontScenario.MY_CLOTHES);
        assertThat(StorefrontMessageProcessor.effectiveScenario(
                new StorefrontMessageProcessor.MessagePayload("请描述这张图片", null, photo))).isNull();
        assertThat(StorefrontMessageProcessor.effectiveScenario(
                new StorefrontMessageProcessor.MessagePayload("帮我用裤子搭配上衣", null, photo))).isNull();
        assertThat(StorefrontMessageProcessor.effectiveScenario(
                new StorefrontMessageProcessor.MessagePayload("", null, photo,
                        "TRY_ON_TEMPORARY_OUTFIT", "board", "exact-outfit"))).isNull();
        assertThat(StorefrontMessageProcessor.effectiveScenario(
                new StorefrontMessageProcessor.MessagePayload("", "TOPS", photo))).isEqualTo(StorefrontScenario.TOPS);
        assertThat(StorefrontMessageProcessor.effectiveScenario(
                new StorefrontMessageProcessor.MessagePayload("", null, List.of()))).isNull();
    }

    @Test
    void naturalSelectionContinuesToTheSameAutomaticBoardAndPersistsItsPhotoWait() throws Exception {
        var turns = mock(StorefrontTurnStore.class);
        var ingress = mock(LocalChatIngressService.class);
        var advance = mock(StorefrontSelectionAdvanceService.class);
        when(ingress.submit(eq("guest"), anyString(), eq(List.of()), eq("request-select"))).thenAnswer(call -> {
            com.example.ykdsummer.ai.orchestration.AgentGuideTurnOutcome.complete(
                    new com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Plan(
                            com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Decision.ROUTE,
                            List.of("select_temporary_garment_candidate"), "", "SELECT_OPTION", "SELECT_OPTION",
                            java.util.Set.of(), List.of(), "TEMPORARY_IMAGE", "BOTTOM",
                            com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Constraints.empty(), List.of(), false, .99),
                    List.of(com.example.ykdsummer.ai.model.ToolExecutionEvidence.stateChanged("select_temporary_garment_candidate", "SELECTED", 1)));
            return new ILinkReply.Text("已选中第二件");
        });
        var board = new LocalChatController.AttachmentView("拼接图", "image/png", "/protected-board", 0, null);
        var next = List.of(new com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction("TRY_ON_PHOTO", "上传照片"));
        when(advance.advance(eq("journey"), eq("guest"), eq("request-select"), anyString(), eq(List.of()))).thenReturn(
                new StorefrontSelectionAdvanceService.Outcome(new LocalChatController.MessageView("IMAGE", "搭配图已完成", List.of(board)),
                        next, StorefrontTurnStore.WorkflowTransition.awaitTryOnPhoto("TRY_ON_TEMPORARY_OUTFIT", "exact-v2")));
        var processor = spy(new StorefrontMessageProcessor(ingress, mock(LocalImageAssetStore.class), turns, new ObjectMapper()));
        processor.setSelectionAdvance(advance);
        doReturn(List.of(board)).when(processor).persistReplyAttachments(anyString(), anyString(), any());
        var operation = new StorefrontTurnStore.Operation("journey", "request-select", "MESSAGE",
                new ObjectMapper().writeValueAsString(new StorefrontMessageProcessor.MessagePayload("就第二件吧", null, List.of())), "guest");
        processor.execute(operation, "worker");
        var response = org.mockito.ArgumentCaptor.forClass(LocalChatController.MessageView.class);
        verify(turns).completeOperation(eq(operation), anyString(), eq(200), response.capture(), any(),
                org.mockito.ArgumentMatchers.argThat(t -> t.kind() == StorefrontTurnStore.WorkflowTransitionKind.AWAIT_TRY_ON_PHOTO));
        org.assertj.core.api.Assertions.assertThat(response.getValue().attachments()).containsExactly(board);
        org.assertj.core.api.Assertions.assertThat(response.getValue().actions()).isEqualTo(next);
        verify(advance).advance("journey", "guest", "request-select", "已选中第二件", List.of());
    }
    @Test
    void consentWithAnExistingPersonPhotoReusesItAndClearsWaitOnlyAfterTaskProof() throws Exception {
        var turns = mock(StorefrontTurnStore.class);
        when(turns.pendingTryOnPhoto("journey"))
                .thenReturn(new StorefrontTurnStore.PendingWorkflow("TRY_ON_SELECTED_OUTFIT", "board", "v1"));
        var templates = mock(com.example.ykdsummer.fashion.application.FashionPersonTemplateService.class);
        when(templates.active("guest")).thenReturn(java.util.Optional.of(
                mock(com.example.ykdsummer.fashion.domain.FashionPersonTemplate.class)));
        var ingress = mock(LocalChatIngressService.class);
        when(ingress.submit(eq("guest"), contains("无需重复上传全身照"), eq(List.of()), eq("request-try")))
                .thenAnswer(call -> {
                    com.example.ykdsummer.ai.orchestration.AgentGuideTurnOutcome.complete(
                            new com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Plan(
                                    com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Decision.ROUTE,
                                    List.of("virtual_try_on_selected_outfit"), "", "TRY_ON", "TRY_ON", java.util.Set.of(),
                                    List.of(), "UNSPECIFIED", "UNSPECIFIED",
                                    com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Constraints.empty(), List.of(), true, .99),
                            List.of(com.example.ykdsummer.ai.model.ToolExecutionEvidence.taskCreated(
                                    "virtual_try_on_selected_outfit", "RUNNING", 1)));
                    return new ILinkReply.Text("试穿已经开始。");
                });
        var processor = new StorefrontMessageProcessor(ingress, mock(LocalImageAssetStore.class), turns, new ObjectMapper());
        processor.setPersonTemplates(templates);
        var operation = new StorefrontTurnStore.Operation("journey", "request-try", "MESSAGE",
                new ObjectMapper().writeValueAsString(new StorefrontMessageProcessor.MessagePayload("那就试试吧", null, List.of())), "guest");
        processor.execute(operation, "worker");
        verify(turns).completeOperation(eq(operation), anyString(), eq(200), any(), any(),
                org.mockito.ArgumentMatchers.argThat(transition ->
                        transition.kind() == StorefrontTurnStore.WorkflowTransitionKind.CLEAR));
    }

    @Test
    void semanticDeclineClearsPhotoWaitWithoutParsingTheUsersSentence() throws Exception {
        var turns = mock(StorefrontTurnStore.class);
        when(turns.pendingTryOnPhoto("journey"))
                .thenReturn(new StorefrontTurnStore.PendingWorkflow("TRY_ON_SELECTED_OUTFIT", "board", "v1"));
        var ingress = mock(LocalChatIngressService.class);
        when(ingress.submit(eq("guest"), anyString(), eq(List.of()), eq("request-decline")))
                .thenAnswer(call -> {
                    com.example.ykdsummer.ai.orchestration.AgentGuideTurnOutcome.complete(
                            new com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Plan(
                                    com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Decision.ROUTE,
                                    List.of(), "", "DECLINE_TRY_ON", "DECLINE_TRY_ON", java.util.Set.of(), List.of(),
                                    "UNSPECIFIED", "UNSPECIFIED",
                                    com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Constraints.empty(), List.of(), false, .99));
                    return new ILinkReply.Text("好，先保留这套搭配。");
                });
        var processor = new StorefrontMessageProcessor(ingress, mock(LocalImageAssetStore.class), turns, new ObjectMapper());
        var payload = new StorefrontMessageProcessor.MessagePayload("我今天就挑到这里啦", null, List.of());
        var operation = new StorefrontTurnStore.Operation("journey", "request-decline", "MESSAGE",
                new ObjectMapper().writeValueAsString(payload), "guest");
        processor.execute(operation, "worker");
        verify(turns).completeOperation(eq(operation), anyString(), eq(200), any(), any(),
                org.mockito.ArgumentMatchers.argThat(transition ->
                        transition.kind() == StorefrontTurnStore.WorkflowTransitionKind.CLEAR));
    }

    @Test
    void generatedSelectedOutfitBoardOffersTryOnAndCommitsPhotoBinding() throws Exception {
        StorefrontTurnStore turns = mock(StorefrontTurnStore.class);
        LocalChatIngressService ingress = mock(LocalChatIngressService.class);
        FashionSelectedOutfitStore outfits = selectedOutfit();
        var attachment = new LocalChatController.AttachmentView("搭配图", "image/png", "/asset/1", 0, null);
        StorefrontMessageProcessor processor = spy(new StorefrontMessageProcessor(ingress,
                mock(LocalImageAssetStore.class), turns, new ObjectMapper()));
        processor.setSelectedOutfits(outfits);
        doReturn(List.of(attachment)).when(processor).persistReplyAttachments(anyString(), anyString(), any());
        when(ingress.submit(eq("guest"), anyString(), eq(List.of()), eq("request-board")))
                .thenReturn(new ILinkReply.Image(png(), "搭配图已生成"));
        var payload = new StorefrontMessageProcessor.MessagePayload("生成搭配图", null, List.of());
        var operation = new StorefrontTurnStore.Operation("journey", "request-board", "MESSAGE",
                new ObjectMapper().writeValueAsString(payload), "guest");

        processor.execute(operation, "worker");

        var transition = org.mockito.ArgumentCaptor.forClass(StorefrontTurnStore.WorkflowTransition.class);
        var response = org.mockito.ArgumentCaptor.forClass(LocalChatController.MessageView.class);
        verify(turns).completeOperation(eq(operation), anyString(), eq(200), response.capture(), any(), transition.capture());
        assertThat(response.getValue().actions()).extracting(
                com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction::id)
                .contains("TRY_ON_PHOTO", "CANCEL_TRY_ON", "BACK_TO_CANDIDATES", "MORE_OPTIONS", "DISLIKE");
        assertThat(response.getValue().text()).contains("要不要看看这套穿在你身上的效果", "全身照", "接着");
        assertThat(transition.getValue().kind())
                .isEqualTo(StorefrontTurnStore.WorkflowTransitionKind.AWAIT_TRY_ON_PHOTO);
        assertThat(transition.getValue().actionCode()).isEqualTo("TRY_ON_SELECTED_OUTFIT");
        assertThat(transition.getValue().outfitFingerprint())
                .isEqualTo(StorefrontTurnStore.fingerprint(FashionSelectedOutfitStore.identityKey(
                        outfits.selected("guest").orElseThrow())));
    }

    @Test
    void textReplyWhileWaitingKeepsTryOnContextForTheLlmInsteadOfStartingOver() throws Exception {
        StorefrontTurnStore turns = mock(StorefrontTurnStore.class);
        when(turns.pendingTryOnPhoto("journey"))
                .thenReturn(new StorefrontTurnStore.PendingWorkflow("TRY_ON_SELECTED_OUTFIT", "board-request", "outfit-v1"));
        when(turns.sessionFeedbackContext("journey"))
                .thenReturn("[可信门店本轮反馈：避免重新推荐用户点过不喜欢的搭配。]");
        LocalChatIngressService ingress = mock(LocalChatIngressService.class);
        when(ingress.submit(eq("guest"), contains("内部门店待办"), eq(List.of()), eq("request-yes")))
                .thenReturn(new ILinkReply.Text("好，上传全身照即可。"));
        StorefrontMessageProcessor processor = new StorefrontMessageProcessor(ingress,
                mock(LocalImageAssetStore.class), turns, new ObjectMapper());
        var payload = new StorefrontMessageProcessor.MessagePayload("嗯嗯", null, List.of());
        var operation = new StorefrontTurnStore.Operation("journey", "request-yes", "MESSAGE",
                new ObjectMapper().writeValueAsString(payload), "guest");

        processor.execute(operation, "worker");

        verify(ingress).submit(eq("guest"), contains("用户表达同意但未附照片"), eq(List.of()), eq("request-yes"));
        verify(ingress).submit(eq("guest"), contains("避免重新推荐用户点过不喜欢的搭配"), eq(List.of()),
                eq("request-yes"));
        verify(turns).completeOperation(eq(operation), anyString(), eq(200), any(), any(), any());
    }

    private static FashionSelectedOutfitStore selectedOutfit() {
        FashionSelectedOutfitStore store = new FashionSelectedOutfitStore();
        var option = new FashionSelectedOutfitStore.Option(1, List.of(
                new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE", 0, "top-1", "白色衬衫", "TOP",
                        "SHIRT", "WHITE", "public-assets", "top-image", 2),
                new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE", 0, "bottom-1", "灰色直筒裤", "BOTTOM",
                        "PANTS", "GRAY", "public-assets", "bottom-image", 3)),
                "白色衬衫 + 灰色直筒裤", "EXTERNAL_CANDIDATE_PAIR", List.of());
        store.open("guest", "recommendation", "EXTERNAL_CANDIDATE_PAIR", List.of(option));
        store.markBoardsComposed("guest", List.of(option));
        return store;
    }

    @Test void retakeUploadRetainsTheExactPendingTryOnInsteadOfBecomingAnUnrelatedPhotoUpdate() {
        var turns=mock(StorefrontTurnStore.class);var assets=mock(LocalImageAssetStore.class);
        when(turns.enqueue(anyString(),anyString(),eq("MESSAGE"),anyString(),any(),any())).thenReturn(new StorefrontTurnStore.OperationSnapshot("r","QUEUED",202,null));
        var photo=mock(LocalImageAssetStore.StoredImage.class);when(photo.assetId()).thenReturn("photo");when(photo.version()).thenReturn(1);
        when(assets.saveIncomingIdempotent(anyString(),anyString(),any(),anyString(),anyString())).thenReturn(photo);
        when(turns.pendingTryOnPhoto("journey")).thenReturn(new StorefrontTurnStore.PendingWorkflow("TRY_ON_SELECTED_OUTFIT","board-request","exact-outfit"));
        var processor=new StorefrontMessageProcessor(mock(LocalChatIngressService.class),assets,turns,new ObjectMapper());
        processor.enqueue("journey","guest","00000000-0000-0000-0000-000000000001","",null,
            List.of(new com.example.ykdsummer.ai.model.AiImage("image/png",new byte[]{1},com.example.ykdsummer.ai.model.AiImage.Detail.AUTO)),StorefrontPhotoPurpose.REPLACE_PERSON);
        var payload=org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(turns).enqueue(eq("journey"),anyString(),eq("MESSAGE"),anyString(),payload.capture(),any());
        var message=(StorefrontMessageProcessor.MessagePayload)payload.getValue();
        assertThat(message.workflowAction()).isEqualTo("TRY_ON_SELECTED_OUTFIT");
        assertThat(message.workflowSourceRequestId()).isEqualTo("board-request");
        assertThat(message.workflowOutfitFingerprint()).isEqualTo("exact-outfit");
    }

    private static byte[] png() throws Exception {
        BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, Color.WHITE.getRGB());
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        }
    }
}
