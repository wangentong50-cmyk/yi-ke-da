package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.example.ykdsummer.ai.model.AiImage;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.common.security.OpaqueUserKey;
import com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction;
import com.example.ykdsummer.localchat.LocalChatIngressService;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StorefrontOwnClothesServiceTest {
    @TempDir Path root;

    @Test void fullPersonPhotoOffersBothExactGarmentsAndTheButtonSearchesTheOppositeCategory() {
        var images = new LocalImageAssetStore(root);
        var references = new TemporaryGarmentReferenceStore();
        var ingress = mock(LocalChatIngressService.class);
        var service = new StorefrontOwnClothesService(references, images, ingress);
        var preparation = mock(com.example.ykdsummer.fashion.application.TemporaryGarmentCutoutPreparationService.class);
        service.setPreparation(preparation);
        byte[] bytes = new byte[]{1, 2, 3};
        var photo = images.saveIncoming("u", "本人照片", bytes, "image/png");
        references.remember("u", new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,
                "v1", OpaqueUserKey.from("u"), "turn", photo.assetId(), photo.version(), photo.contentHash(), "两件衣物",
                List.of(new TemporaryGarmentImageAnalyzer.Garment("top", "TOP", "RED", "SOLID", "红上衣", "上半身", new BigDecimal(".95")),
                        new TemporaryGarmentImageAnalyzer.Garment("bottom", "BOTTOM", "BLUE", "SOLID", "蓝长裤", "下半身", new BigDecimal(".95")))));
        var choices = service.choices("u", List.of(new AiImage("image/png", bytes, AiImage.Detail.AUTO)));
        assertThat(choices).extracting(QuickAction::label).containsExactly("推荐上装（保留下装）", "推荐下装（保留上装）");
        String top = choices.stream().filter(a -> a.label().equals("推荐下装（保留上装）")).findFirst().orElseThrow().id();
        when(ingress.submit(eq("u"), contains("目标类别=BOTTOM"), eq(List.of()), eq("r"))).thenReturn(new ILinkReply.Text("裤子候选"));
        assertThat(service.execute("u", top, "r").accepted()).isTrue();
        var order = inOrder(preparation, ingress);
        order.verify(preparation).prepare(eq("u"), eq(references.selected("u", images).orElseThrow()));
        order.verify(ingress).submit(eq("u"), anyString(), eq(List.of()), eq("r"));
        verify(ingress).submit(eq("u"), contains(references.selected("u", images).orElseThrow().id()), eq(List.of()), eq("r"));
        assertThat(service.execute("other", top, "r2").accepted()).isFalse();
        verify(preparation, times(1)).prepare(anyString(), any());
        verify(ingress, times(1)).submit(anyString(), anyString(), anyList(), anyString());
        assertThat(service.choices("u", List.of(new AiImage("image/png", new byte[]{9}, AiImage.Detail.AUTO)))).isEmpty();
    }

    @Test void noGarmentsOrMalformedSelectionNeverStartsRecommendation() {
        var ingress = mock(LocalChatIngressService.class);
        var service = new StorefrontOwnClothesService(new TemporaryGarmentReferenceStore(), new LocalImageAssetStore(root), ingress);
        assertThat(service.choices("u", List.of())).isEmpty();
        assertThat(service.execute("u", "OWN_MATCH|forged", "r").accepted()).isFalse();
        verifyNoInteractions(ingress);
    }

    @Test void confirmedGuidePhotoReusesTheExactReferenceAndPassesAllTargetFilters() {
        var images=new LocalImageAssetStore(root);var refs=new TemporaryGarmentReferenceStore();
        var ingress=mock(LocalChatIngressService.class);var service=new StorefrontOwnClothesService(refs,images,ingress);
        var photo=images.saveIncoming("u","本次照片",new byte[]{8,4,2},"image/png");
        remember(refs,photo,List.of(garment("top","TOP","白色条纹上衣")));
        var expected=refs.active("u",images).getFirst();
        when(ingress.submit(eq("u"),anyString(),anyList(),eq("guide"))).thenReturn(new ILinkReply.Text("候选"));
        String query="{\"category\":\"BOTTOM\",\"fit\":\"LOOSE\",\"excluded\":{\"COLOR\":[\"GRAY\"]}}";
        assertThat(service.recommendConfirmedReference("u",expected,"guide",query).accepted()).isTrue();
        assertThat(refs.selected("u",images)).contains(expected);
        verify(ingress).submit(eq("u"),argThat(p->p.contains(expected.id())&&p.contains("目标类别=BOTTOM")&&p.contains(query)),eq(List.of()),eq("guide"));
        assertThat(service.recommendConfirmedReference("other",expected,"forged",query).accepted()).isFalse();
        images.deleteVersion("u",photo.assetId(),photo.version());
        assertThat(service.recommendConfirmedReference("u",expected,"expired",query).accepted()).isFalse();
        verify(ingress,times(1)).submit(anyString(),anyString(),anyList(),anyString());
    }

    @Test void currentOwnedAnalysisWorksEvenWhenHistoryListingOmitsThePhoto() {
        var images = spy(new LocalImageAssetStore(root));
        var references = new TemporaryGarmentReferenceStore();
        var ingress = mock(LocalChatIngressService.class);
        byte[] bytes = {2, 4, 6};
        var photo = images.saveIncoming("u", "本轮照片", bytes, "image/png");
        remember(references, photo, List.of(garment("top", "TOP", "灰色条纹上衣"),
                garment("bottom", "BOTTOM", "灰色宽松裤子")));
        doReturn(List.of()).when(images).recent(eq("u"), anyInt());
        var service = new StorefrontOwnClothesService(references, images, ingress);
        assertThat(service.choices("u", List.of(new AiImage("image/png", bytes))))
                .extracting(QuickAction::label).containsExactly("推荐上装（保留下装）", "推荐下装（保留上装）");
        assertThat(references.pendingChoice("u", images)).allSatisfy(g -> assertThat(g.assetId()).isEqualTo(photo.assetId()));
        verify(images, never()).recent(anyString(), anyInt());
        assertThat(service.choices("other", List.of(new AiImage("image/png", bytes)))).isEmpty();
        assertThat(service.choices("u", List.of(new AiImage("image/png", new byte[]{99})))).isEmpty();
        verifyNoInteractions(ingress);
    }

    @Test void aSingleVisibleGarmentStillOffersAnExactButtonAndOuterwearCanBeKept() {
        var images = new LocalImageAssetStore(root);
        var references = new TemporaryGarmentReferenceStore();
        var ingress = mock(LocalChatIngressService.class);
        var service = new StorefrontOwnClothesService(references, images, ingress);
        byte[] bytes = {7, 8, 9};
        var photo = images.saveIncoming("u", "外套照片", bytes, "image/png");
        references.remember("u", new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,
                "v1", OpaqueUserKey.from("u"), "turn", photo.assetId(), photo.version(), photo.contentHash(), "一件外套",
                List.of(new TemporaryGarmentImageAnalyzer.Garment("outerwear", "OUTERWEAR", "ORANGE", "SOLID",
                        "橙色外套", "上半身", new BigDecimal(".95")))));
        var choices = service.choices("u", List.of(new AiImage("image/png", bytes, AiImage.Detail.AUTO)));
        assertThat(choices).extracting(QuickAction::label).containsExactly("推荐下装（保留上装）");
        when(ingress.submit(eq("u"), contains("目标类别=BOTTOM"), eq(List.of()), eq("r")))
                .thenReturn(new ILinkReply.Text("裤子候选"));
        assertThat(references.selected("u", images)).isEmpty();
        assertThat(service.execute("u", choices.getFirst().id(), "r").accepted()).isTrue();
        assertThat(references.selected("u", images)).isPresent();
    }

    @Test void repeatedPhotoAliasesNeverMultiplyGarmentChoicesOrSelectOldAnalysis() {
        var images = new LocalImageAssetStore(root);
        var references = new TemporaryGarmentReferenceStore();
        var ingress = mock(LocalChatIngressService.class);
        var service = new StorefrontOwnClothesService(references, images, ingress);
        byte[] bytes = {3, 6, 9};
        var old = images.saveIncoming("u", "旧照片", bytes, "image/png");
        remember(references, old, List.of(garment("top", "TOP", "旧的上衣描述"), garment("bottom", "BOTTOM", "旧的裤子描述")));
        var current = images.saveIncoming("u", "本次照片", bytes, "image/png");
        remember(references, current, List.of(garment("top", "TOP", "本次上衣"), garment("bottom", "BOTTOM", "本次裤子")));
        var choices = service.choices("u", List.of(new AiImage("image/png", bytes)));
        assertThat(choices).hasSize(2);
        assertThat(references.pendingChoice("u", images)).allSatisfy(g -> assertThat(g.assetId()).isEqualTo(current.assetId()));
        when(ingress.submit(eq("u"), anyString(), anyList(), eq("r"))).thenReturn(new ILinkReply.Text("新候选"));
        assertThat(service.execute("u", choices.getFirst().id(), "r").accepted()).isTrue();
        assertThat(references.selected("u", images)).get().extracting(TemporaryGarmentReferenceStore.Reference::assetId)
                .isEqualTo(current.assetId());
    }

    @Test void realLayeredTopsAskOnlyAfterDirectionAndPreserveExactChoice() {
        var images = new LocalImageAssetStore(root);
        var references = new TemporaryGarmentReferenceStore();
        var ingress = mock(LocalChatIngressService.class);
        var service = new StorefrontOwnClothesService(references, images, ingress);
        byte[] bytes = {4, 8, 12};
        var current = images.saveIncoming("u", "叠穿照片", bytes, "image/png");
        remember(references, current, List.of(garment("inner", "TOP", "白色内搭"),
                garment("outer", "OUTERWEAR", "蓝色外套"), garment("bottom", "BOTTOM", "灰色裤子")));
        var choices = service.choices("u", List.of(new AiImage("image/png", bytes)));
        assertThat(choices).hasSize(2);
        String ambiguous = choices.get(1).id();
        assertThat(service.execute("u", ambiguous, "r").accepted()).isTrue();
        var followup = service.clarificationActions("u", ambiguous);
        assertThat(followup).hasSize(2);
        assertThat(references.selected("u", images)).isEmpty();
        verifyNoInteractions(ingress);
        assertThat(service.clarificationActions("other", ambiguous)).isEmpty();
        when(ingress.submit(eq("u"), anyString(), anyList(), eq("r2"))).thenReturn(new ILinkReply.Text("候选"));
        assertThat(service.execute("u", followup.getFirst().id(), "r2").accepted()).isTrue();
        assertThat(references.selected("u", images)).get().extracting(TemporaryGarmentReferenceStore.Reference::id)
                .isEqualTo(followup.getFirst().id().split("\\|")[2]);
        assertThat(service.execute("u", ambiguous, "stale").accepted()).isFalse();
    }

    @Test void uncertainAndNonClothingItemsDoNotBecomeDirections() {
        var images = new LocalImageAssetStore(root);
        var references = new TemporaryGarmentReferenceStore();
        var service = new StorefrontOwnClothesService(references, images, mock(LocalChatIngressService.class));
        byte[] bytes = {5, 10, 15};
        var current = images.saveIncoming("u", "模糊照片", bytes, "image/png");
        remember(references, current, List.of(new TemporaryGarmentImageAnalyzer.Garment("top", "TOP", "UNKNOWN",
                "UNKNOWN", "模糊上衣", "上半身", new BigDecimal(".4")), garment("bag", "BAG", "包")));
        assertThat(service.choices("u", List.of(new AiImage("image/png", bytes)))).isEmpty();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"TOP","BOTTOM","OUTERWEAR"})
    void confirmedDirectionAndColorContinuationBindTheSameOwnedOriginal(String role) {
        var images=new LocalImageAssetStore(root);var refs=new TemporaryGarmentReferenceStore();
        var ingress=mock(LocalChatIngressService.class);var service=new StorefrontOwnClothesService(refs,images,ingress);
        var photo=images.saveIncoming("u","original",new byte[]{4,3,2},"image/png");
        var result=new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,"v1",OpaqueUserKey.from("u"),"turn",photo.assetId(),photo.version(),photo.contentHash(),"",List.of(garment("original",role,"original")));
        String prompt="BOTTOM".equals(role)?"保留照片中的这条裤子，推荐上装来搭配":"保留照片中的这件"+("OUTERWEAR".equals(role)?"外套":"上衣")+"，推荐下装来搭配";
        var view=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.View("photo",3,"READY","",result,prompt);
        when(ingress.submit(eq("u"),anyString(),anyList(),eq("continue"))).thenAnswer(a->{
            var bound=com.example.ykdsummer.ai.orchestration.ConfirmedPhotoMatchContext.current();
            assertThat(bound).isNotNull();assertThat(bound.originalRole()).isEqualTo(role);
            assertThat(bound.reference().assetId()).isEqualTo(photo.assetId());
            return new ILinkReply.Text("candidates");
        });
        assertThat(service.resumeConfirmedRecognition("u",view,"continue","{\"category\":\""+("BOTTOM".equals(role)?"TOP":"BOTTOM")+"\"}")).get().extracting(com.example.ykdsummer.localchat.LocalChatWorkflowActionService.Result::accepted).isEqualTo(true);
        assertThat(service.resumeConfirmedRecognition("other",view,"forged","")).isEmpty();
        assertThat(service.resumeConfirmedRecognition("u",new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.View("photo",3,"NEEDS_CONFIRMATION","",result,prompt),"pending","")).isEmpty();
        assertThat(service.resumeConfirmedRecognition("u",new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.View("photo",3,"READY","",result,"只识别上传衣物"),"inspection","")).isEmpty();
        images.deleteVersion("u",photo.assetId(),photo.version());
        assertThat(service.resumeConfirmedRecognition("u",view,"expired","")).isEmpty();
        verify(ingress,times(1)).submit(anyString(),anyString(),anyList(),anyString());
    }

    private static TemporaryGarmentImageAnalyzer.Garment garment(String id, String category, String description) {
        return new TemporaryGarmentImageAnalyzer.Garment(id, category, "UNKNOWN", "SOLID", description, "可见区域", new BigDecimal(".95"));
    }

    private static void remember(TemporaryGarmentReferenceStore references, LocalImageAssetStore.StoredImage image,
                                 List<TemporaryGarmentImageAnalyzer.Garment> garments) {
        references.remember("u", new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,
                "v1", OpaqueUserKey.from("u"), "turn", image.assetId(), image.version(), image.contentHash(), "本次衣物", garments));
    }
}
