package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.fashion.application.FashionPersonTemplateService;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction;
import com.example.ykdsummer.localchat.LocalChatWorkflowActionService;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class StorefrontSelectionAdvanceServiceTest {
    private final LocalChatWorkflowActionService workflows = mock(LocalChatWorkflowActionService.class);
    private final TemporaryGarmentReferenceStore references = mock(TemporaryGarmentReferenceStore.class);
    private final FashionSelectedOutfitStore outfits = mock(FashionSelectedOutfitStore.class);
    private final LocalImageAssetStore images = mock(LocalImageAssetStore.class);
    private final FashionPersonTemplateService templates = mock(FashionPersonTemplateService.class);
    private final StorefrontSelectionAdvanceService service = new StorefrontSelectionAdvanceService(
            workflows, outfits, references, images, templates);

    @Test void backgroundIdentityChangesWhenUserCorrectsAnchorColorEvenOnSameImageVersion() {
        when(references.selectedOutfitIdentity("u",images)).thenReturn(Optional.of("pair"));
        var now=java.time.Instant.now();
        var black=new TemporaryGarmentReferenceStore.Reference("anchor","image",1,"top","hash","top","TOP","BLACK","STRIPED",java.math.BigDecimal.ONE,now);
        var navy=new TemporaryGarmentReferenceStore.Reference("anchor","image",1,"top","hash","top","TOP","NAVY","STRIPED",java.math.BigDecimal.ONE,now);
        when(references.selected("u",images)).thenReturn(Optional.of(black));String before=service.currentBoardIdentity("u");
        when(references.selected("u",images)).thenReturn(Optional.of(navy));assertThat(service.currentBoardIdentity("u")).isNotEqualTo(before);
        verifyNoInteractions(workflows);
    }

    @Test void verifiedReadyPhotoAndBoardOverrideStaleModelUploadAndPendingInstructions() {
        var photos = mock(StorefrontPersonPhotoService.class);
        service.setPersonPhotos(photos);
        when(photos.ready("j", "u")).thenReturn(true);
        when(references.boardReadyForCurrentSelection("u", images)).thenReturn(true);
        when(references.selectedOutfitIdentity("u", images)).thenReturn(Optional.of("selected-v3"));
        when(workflows.execute("u", "MAKE_BOARD", "r:auto-MAKE_BOARD"))
                .thenReturn(new LocalChatWorkflowActionService.Result(true, "搭配图仍在生成，请重新上传全身照",
                        new ILinkReply.Image(java.util.Base64.getDecoder().decode(
                                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+c7xkAAAAASUVORK5CYII="), "搭配图"), 200));
        var result = service.advance("j", "u", "r", "请再上传全身照", List.of());
        assertThat(result.reply().text()).contains("已经做好", "试穿这套", "本次照片")
                .doesNotContain("重新上传", "请再上传", "仍在生成");
        assertThat(result.actions().getFirst().label()).isEqualTo("试穿这套");
        assertThat(result.reply().attachments()).hasSize(1);
    }

    @Test void aSelectedUploadAndCompanionAutomaticallyReturnABoardAndBindTheExactOutfit() {
        var singles=mock(StorefrontSingleTryOnService.class);service.setSingleTryOn(singles);
        when(references.boardReadyForCurrentSelection("u", images)).thenReturn(true);
        when(references.selectedOutfitIdentity("u", images)).thenReturn(Optional.of("selected-v3"));
        when(workflows.execute("u", "MAKE_BOARD", "request:auto-MAKE_BOARD"))
                .thenReturn(new LocalChatWorkflowActionService.Result(true, "已完成",
                        new ILinkReply.Image(java.util.Base64.getDecoder().decode(
                                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+c7xkAAAAASUVORK5CYII="), "搭配图"), 200));
        var result = service.advance("u", "request", "已选中蓝色裤子", List.of(new QuickAction("MAKE_BOARD", "看搭配效果")));
        assertThat(result.reply().attachments()).hasSize(1);
        assertThat(result.actions()).extracting(QuickAction::id).contains("TRY_ON_PHOTO").doesNotContain("MAKE_BOARD");
        assertThat(result.transition().kind()).isEqualTo(StorefrontTurnStore.WorkflowTransitionKind.AWAIT_TRY_ON_PHOTO);
        assertThat(result.transition().outfitFingerprint()).isEqualTo(StorefrontTurnStore.fingerprint("selected-v3"));
        verify(workflows, times(1)).execute(anyString(), anyString(), anyString());
        verifyNoInteractions(singles);
    }

    @Test void lackOfWhiteBackgroundPreparationNeverOffersTryOnOrClaimsABoard() {
        when(workflows.execute(anyString(), eq("MAKE_BOARD"), anyString())).thenReturn(
                new LocalChatWorkflowActionService.Result(true, "准备中", new ILinkReply.Text("白底图仍在准备"), 200));
        var result = service.advance("u", "request", "已选中", List.of(new QuickAction("MAKE_BOARD", "看搭配效果")));
        assertThat(result.reply().attachments()).isEmpty();
        assertThat(result.actions()).extracting(QuickAction::id).contains("MAKE_BOARD").doesNotContain("TRY_ON", "TRY_ON_PHOTO");
        assertThat(result.transition().kind()).isEqualTo(StorefrontTurnStore.WorkflowTransitionKind.CLEAR);
    }

    @Test void aSingleCatalogSelectionOffersSingleFittingAndCompanionsWithoutAutomaticallySearching() {
        var result=service.advance("u", "request", "已选上衣", List.of(new QuickAction("FIND_COMPANION", "找互补单品")));
        assertThat(result.actions()).extracting(QuickAction::id).contains("TRY_ON_SINGLE","FIND_COMPANION");
        assertThat(result.reply().text()).isEqualTo("已选上衣");
        assertThat(result.actions()).extracting(QuickAction::label).contains("只试穿这件", "继续搭配另一件");
        verifyNoInteractions(workflows);
    }

    @Test void providerFailureKeepsTheSelectionAndMakesRetryVisibleWithoutRetryingSelection() {
        when(workflows.execute(anyString(), anyString(), anyString())).thenThrow(new IllegalStateException("offline"));
        var result = service.advance("u", "request", "已选中", List.of(new QuickAction("MAKE_BOARD", "看搭配效果")));
        assertThat(result.reply().text()).contains("当前选择已保留", "重试");
        assertThat(result.actions()).extracting(QuickAction::id).contains("MAKE_BOARD");
        assertThat(result.reply().attachments()).isEmpty();
        verify(workflows, times(1)).execute(anyString(), anyString(), anyString());
    }

    @Test void choosingOnlyTheUploadedAnchorDoesNotGenerateAPrematureBoard() {
        assertThat(service.advance("u", "request", "已选衣物", List.of())).isNull();
        verifyNoInteractions(workflows);
    }
}
