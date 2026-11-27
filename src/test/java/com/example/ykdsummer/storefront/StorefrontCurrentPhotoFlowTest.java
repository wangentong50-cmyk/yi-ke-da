package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiImage;
import com.example.ykdsummer.ai.orchestration.CurrentAgentWorkflowIntent;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.localchat.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StorefrontCurrentPhotoFlowTest {
    @TempDir Path directory;
    LocalImageAssetStore images;
    StorefrontTurnStore turns;
    LocalChatIngressService ingress;
    StorefrontPersonPhotoService photos;
    StorefrontMessageProcessor processor;
    TemporaryGarmentReferenceStore references;
    FashionSelectedOutfitStore outfits;
    final ObjectMapper json = new ObjectMapper();
    StorefrontMessageProcessor.ImageRef ref;

    @BeforeEach void setup() {
        images = new LocalImageAssetStore(directory);
        var stored = images.saveIncoming("storefront-timeline:j", "照片", new byte[]{1,2,3}, "image/png");
        ref = new StorefrontMessageProcessor.ImageRef(stored.assetId(), 1, "image/png");
        turns = mock(StorefrontTurnStore.class); ingress = mock(LocalChatIngressService.class);
        photos = mock(StorefrontPersonPhotoService.class); references = mock(TemporaryGarmentReferenceStore.class);
        outfits = mock(FashionSelectedOutfitStore.class);
        processor = new StorefrontMessageProcessor(ingress, images, turns, json);
        processor.setPersonPhotos(photos); processor.setSelectedOutfits(outfits); processor.setTemporaryReferences(references);
        when(photos.remember(eq("j"), eq("u"), anyString(), eq(ref), any(), eq(true)))
                .thenReturn(new StorefrontPersonPhotoService.Capture(true, true, ""));
        when(photos.activate("j", "u")).thenReturn(true);
    }
    StorefrontTurnStore.Operation operation(StorefrontMessageProcessor.MessagePayload payload) throws Exception {
        return new StorefrontTurnStore.Operation("j", "r", "MESSAGE", json.writeValueAsString(payload), "u");
    }

    @Test void explicitRetakeUpdatesOnlyThePersonAndOffersTrialForTheExistingBoard() throws Exception {
        when(outfits.boardReadyForCurrentSelection("u")).thenReturn(true);
        var op = operation(new StorefrontMessageProcessor.MessagePayload("", null, List.of(ref), "", "", "", StorefrontPhotoPurpose.REPLACE_PERSON));
        processor.execute(op, "w");
        var reply = org.mockito.ArgumentCaptor.forClass(LocalChatController.MessageView.class);
        verify(turns).completeOperation(eq(op), eq("w"), eq(200), reply.capture(), any(), argThat(t -> t.kind() == StorefrontTurnStore.WorkflowTransitionKind.NONE));
        assertThat(reply.getValue().text()).contains("照片已更新").doesNotContain("上衣", "下装");
        assertThat(reply.getValue().actions()).extracting(LocalChatCandidateActionService.QuickAction::id).contains("TRY_ON").doesNotContain("TRY_ON_PHOTO");
        verifyNoInteractions(ingress); verify(outfits, never()).clear(anyString()); verify(references, never()).clearUser(anyString());
    }

    @Test void rejectedRetakeDoesNotStartFittingOrResetTheOutfit() throws Exception {
        when(photos.remember(eq("j"), eq("u"), anyString(), eq(ref), any(), eq(true)))
                .thenReturn(new StorefrontPersonPhotoService.Capture(false, false, "双脚没有入镜"));
        var op = operation(new StorefrontMessageProcessor.MessagePayload("", null, List.of(ref), "", "", "", StorefrontPhotoPurpose.REPLACE_PERSON));
        processor.execute(op, "w");
        var reply = org.mockito.ArgumentCaptor.forClass(LocalChatController.MessageView.class);
        verify(turns).completeOperation(eq(op), anyString(), eq(200), reply.capture(), any(), any());
        assertThat(reply.getValue().text()).contains("双脚", "原来的照片和搭配已保留");
        verifyNoInteractions(ingress); verify(outfits, never()).clear(anyString());
    }

    @Test void confirmedTryOnChecksAndActivatesPersonBeforeIngressAndIgnoresGarmentQuestions() throws Exception {
        var option = new FashionSelectedOutfitStore.Option(1, List.of(
                new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE", 0, "top", "上衣", "TOP", "SHIRT", "WHITE", "public", "top", 1),
                new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE", 0, "bottom", "下装", "BOTTOM", "PANTS", "GRAY", "public", "bottom", 1)), "搭配", "EXTERNAL", List.of());
        outfits = new FashionSelectedOutfitStore(); outfits.open("u", "rec", "EXTERNAL", List.of(option)); outfits.markBoardsComposed("u", List.of(option));
        processor.setSelectedOutfits(outfits);
        String fingerprint = StorefrontOutfitIdentity.fingerprint("u", "TRY_ON_SELECTED_OUTFIT", outfits, references, images);
        when(turns.pendingTryOnPhoto("j")).thenReturn(new StorefrontTurnStore.PendingWorkflow("TRY_ON_SELECTED_OUTFIT", "board", fingerprint));
        when(turns.pendingTryOnPhoto("j", "board")).thenReturn(true);
        var workflow = mock(PhotoRecognitionWorkflow.class); when(workflow.pending("j", "u")).thenReturn(true);
        processor.setPhotoRecognition(workflow);
        when(ingress.submit(eq("u"), anyString(), anyList(), eq("r"))).thenAnswer(call -> {
            assertThat(CurrentAgentWorkflowIntent.isTryOnSelectedOutfit()).isTrue();
            assertThat(OwnPhotoRecognitionContext.awaitingDirection()).isFalse();
            CurrentAgentWorkflowIntent.markTryOnSubmitted();
            return new ILinkReply.Text("试穿已提交，完成后自动发图。");
        });
        var op = operation(new StorefrontMessageProcessor.MessagePayload("", null, List.of(ref), "TRY_ON_SELECTED_OUTFIT", "board", fingerprint, StorefrontPhotoPurpose.TRY_ON));
        processor.execute(op, "w");
        var ordered = inOrder(photos, ingress);
        ordered.verify(photos).remember(eq("j"), eq("u"), eq("r"), eq(ref), any(AiImage.class), eq(true));
        ordered.verify(photos).activate("j", "u"); ordered.verify(ingress).submit(eq("u"), anyString(), anyList(), eq("r"));
        var reply = org.mockito.ArgumentCaptor.forClass(LocalChatController.MessageView.class);
        verify(turns).completeOperation(eq(op), anyString(), eq(200), reply.capture(), any(), argThat(t -> t.kind() == StorefrontTurnStore.WorkflowTransitionKind.CLEAR));
        assertThat(reply.getValue().text()).contains("试穿已提交").doesNotContain("上衣找下装");
        verify(references, never()).clearUser(anyString());
    }
}
