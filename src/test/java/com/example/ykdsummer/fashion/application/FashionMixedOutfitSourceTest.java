package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.ai.tool.*;
import com.example.ykdsummer.common.security.OpaqueUserKey;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.fashion.config.FashionTryOnProperties;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class FashionMixedOutfitSourceTest {
    @TempDir Path directory;
    String user="mixed-member";LocalImageAssetStore images;TemporaryGarmentReferenceStore refs;
    FashionSelectedOutfitService boards;FashionSelectedOutfitStore selections;TemporaryGarmentSelectedOutfitCoordinator coordinator;
    FashionSelectedOutfitStore.Option selected;FashionReferenceService catalog;FashionReferenceGarment catalogGarment;
    LocalImageAssetStore.StoredImage photo;String target;
    void prepare(String retained)throws Exception {
        images=new LocalImageAssetStore(directory);photo=images.saveIncoming(user,"public person fixture",png(Color.BLACK),"image/png");
        refs=new TemporaryGarmentReferenceStore();var observation=new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,
            TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,OpaqueUserKey.from(user),"fixture",photo.assetId(),1,photo.contentHash(),"fixture",
            List.of(new TemporaryGarmentImageAnalyzer.Garment("retained",retained,"BLACK","SOLID","own garment","region",new BigDecimal(".95"))));
        var anchor=refs.remember(user,observation).getFirst();refs.rememberGuideChoice(user,List.of(anchor.id()));refs.selectPending(user,1,images).orElseThrow();
        target="BOTTOM".equals(retained)?"TOP":"BOTTOM";String sub="TOP".equals(target)?"SHIRT":"JEANS";
        var publicImage=images.saveIncoming(FashionReferenceImportService.PUBLIC_ASSET_OWNER,"public item",png(Color.GRAY),"image/png");
        var item=new FashionExternalCandidate("DATASET-FIXTURE-2","gray companion",target,sub,"","DARK_GRAY",List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"FIXTURE",2,2,1,
            publicImage.assetId(),publicImage.version(),"image/png","",publicImage.contentHash());
        var external=new TemporaryGarmentReferenceStore.ExternalCandidate(item.candidateCode(),item.displayName(),target,sub,item.colorPrimary(),item.fitCode(),item.patternCode(),List.of(),item.imageAssetId(),item.imageAssetVersion(),"EXACT","ACCEPTED");
        refs.rememberExternalCandidates(user,anchor.id(),"COMPANION",target,"dark companion","",List.of(external));String session=refs.currentSessionId(user).orElseThrow();refs.selectExternalCandidate(user,1,images,session).orElseThrow();
        var candidates=mock(FashionDatasetCandidateService.class);when(candidates.findByCandidateCode(item.candidateCode())).thenReturn(Optional.of(item));when(candidates.image(item)).thenReturn(Optional.of(png(Color.GRAY)));
        selections=new FashionSelectedOutfitStore();coordinator=new TemporaryGarmentSelectedOutfitCoordinator(refs,images,candidates,selections,mock(TemporaryImageBufferCleanupService.class));
        var preparation=mock(TemporaryGarmentCutoutPreparationService.class);when(preparation.readyBytes(user,anchor)).thenReturn(Optional.of(png(Color.BLACK)));coordinator.setPreparation(preparation);
        selected=coordinator.prepare(user).option();
        catalog=mock(FashionReferenceService.class);var look=mock(FashionReferenceLook.class);catalogGarment=mock(FashionReferenceGarment.class);
        when(catalogGarment.itemIndex()).thenReturn(2);when(catalogGarment.categoryCode()).thenReturn(target);when(catalogGarment.subCategoryCode()).thenReturn(sub);when(catalogGarment.colorPrimary()).thenReturn("DARK_GRAY");
        when(catalogGarment.cutoutAssetId()).thenReturn(publicImage.assetId());when(catalogGarment.cutoutAssetVersion()).thenReturn(1);when(catalogGarment.attributesJson()).thenReturn("{}");when(look.garments()).thenReturn(List.of(catalogGarment));
        when(catalog.activeByReferenceCode("FIXTURE")).thenReturn(Optional.of(look));boards=new FashionSelectedOutfitService(images);
        ReflectionTestUtils.setField(boards,"colorReferences",catalog);ReflectionTestUtils.setField(boards,"temporaryReferences",refs);
    }
    EffectiveColorPolicy dark(){return new EffectiveColorPolicy(List.of(new ColorConstraint(target,"DARK",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.TONE,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"dark companion",ColorConstraint.Requirement.PREFERRED,true)));}
    @ParameterizedTest @ValueSource(strings={"TOP","BOTTOM","OUTERWEAR"})
    void sourceCopiesPassRealCompositionWithAnActiveScopedColorCondition(String retained)throws Exception {
        prepare(retained);try(var scope=RecommendationPreferenceContext.open(user,"journey","request");var policy=EffectiveColorContext.open(dark())) {
            assertThat(boards.compose(user,selected).bytes()).isNotEmpty();
            assertThat(boards.composeTransientAll(List.of(selected))).hasSize(1);
        }
        assertThat(selected.garments().getFirst().candidateCode()).isEmpty();assertThat(selected.garments().getFirst().origin()).isNotNull();
        assertThat(selected.garments().get(1).assetId()).isNotEqualTo(catalogGarment.cutoutAssetId());
    }
    @Test void wrongColorStillRejectsTheRecommendedItemBeforeImageGeneration()throws Exception {
        prepare("TOP");var light=new EffectiveColorPolicy(List.of(new ColorConstraint(target,"LIGHT",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.TONE,
            ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"light companion",ColorConstraint.Requirement.PREFERRED,true)));
        try(var policy=EffectiveColorContext.open(light)){assertThatThrownBy(()->boards.compose(user,selected)).isInstanceOf(FashionGarmentSourceException.class).hasMessageContaining("颜色条件");}
    }
    @Test void expiredAnchorCannotUseAnOldCutoutEvenWithNoColorCondition()throws Exception {
        prepare("TOP");refs.clearUser(user);assertThatThrownBy(()->boards.compose(user,selected)).isInstanceOf(FashionGarmentSourceException.class).hasMessageContaining("变化");
    }
    @Test void anotherOwnerCannotComposeSomeoneElsesTemporaryOutfit()throws Exception {
        prepare("TOP");assertThatThrownBy(()->boards.compose("another-member",selected)).isInstanceOf(FashionGarmentSourceException.class).hasMessageContaining("归属");
    }
    @Test void copiedImageMustStillMatchItsOriginalHashAndVersion()throws Exception {
        prepare("TOP");var g=selected.garments().get(1);var o=g.origin();
        var changed=new FashionSelectedOutfitStore.Garment(g.scope(),0,g.candidateCode(),g.displayName(),g.role(),g.categoryCode(),g.colorPrimary(),g.assetOwner(),g.assetId(),g.assetVersion(),
            new FashionSelectedOutfitStore.GarmentOrigin(o.referenceId(),o.sessionId(),o.sourceOwner(),o.sourceAssetId(),o.sourceVersion(),"wrong-hash",o.renderedHash()));
        var option=new FashionSelectedOutfitStore.Option(1,List.of(selected.garments().getFirst(),changed),"tampered","mixed",List.of());
        assertThatThrownBy(()->boards.compose(user,option)).isInstanceOf(FashionGarmentSourceException.class).hasMessageContaining("变化");
    }
    @Test void realCompositionThenTryOnSubmissionAndCompletionUseTheSameMixedSources()throws Exception {
        prepare("TOP");var templates=mock(FashionPersonTemplateService.class);var template=mock(FashionPersonTemplate.class);
        when(template.id()).thenReturn("person");when(template.sourceAssetId()).thenReturn(photo.assetId());when(template.sourceAssetVersion()).thenReturn(1);when(templates.active(user)).thenReturn(Optional.of(template));
        var renderer=mock(VirtualTryOnService.class);when(renderer.render(eq(user),any(),any(),anyString(),any(),anyString(),any(FashionTryOnContract.class))).thenReturn(VirtualTryOnService.TryOnResult.reviewed(png(Color.BLUE),null,"PASS\nReviewed frozen sources"));
        var tasks=new ImageTaskStatusStore();var work=new AtomicReference<Runnable>();var completion=new AtomicReference<ImageTaskCompletionEvent>();
        var inspection=mock(ImageInspectionService.class);when(inspection.inspectAuditReferences(any(),anyString(),eq(ImageInspectionService.AuditScope.TARGET_GARMENT))).thenReturn("PASS\nOriginal photo fixture reviewed");
        var fitting=new FashionSelectedOutfitTryOnService(selections,boards,templates,renderer,images,inspection,tasks,r->{work.set(r);return true;},completion::set,new FashionTryOnProperties());
        FashionSelectedOutfitTryOnService.Submission submitted;
        try(var policy=EffectiveColorContext.open(dark())){submitted=fitting.submit(user);}
        work.get().run();assertThat(tasks.find(user,submitted.task().taskId()).orElseThrow().status()).isEqualTo(ImageTaskStatusStore.Status.SUCCEEDED);
        assertThat(completion.get()).isNotNull();assertThat(completion.get().failed()).isFalse();
        verify(inspection).inspectAuditReferences(any(),contains("原照片可见衣物"),eq(ImageInspectionService.AuditScope.TARGET_GARMENT));
    }
    @Test void provenanceSurvivesPersistedJsonAndMissingLegacyBindingCannotBypassValidation()throws Exception {
        prepare("TOP");var json=new com.fasterxml.jackson.databind.ObjectMapper();
        assertThat(json.readValue(json.writeValueAsString(selected),FashionSelectedOutfitStore.Option.class)).isEqualTo(selected);
        var g=selected.garments().getFirst();var legacy=new FashionSelectedOutfitStore.Garment(g.scope(),0,g.candidateCode(),g.displayName(),g.role(),g.categoryCode(),g.colorPrimary(),g.assetOwner(),g.assetId(),g.assetVersion());
        var option=new FashionSelectedOutfitStore.Option(1,List.of(legacy,selected.garments().get(1)),"old","mixed",List.of());
        assertThatThrownBy(()->boards.compose(user,option)).isInstanceOf(FashionGarmentSourceException.class).hasMessageContaining("来源记录不完整");
    }
    @Test void originalCatalogVersionChangeRejectsAnOtherwiseValidPrivateCopy()throws Exception {
        prepare("TOP");when(catalogGarment.cutoutAssetVersion()).thenReturn(2);
        assertThatThrownBy(()->boards.compose(user,selected)).isInstanceOf(FashionGarmentSourceException.class).hasMessageContaining("变化");
    }
    @Test void catalogOutageIsARecoverableSourceFailureAndNeverAnInvalidColorCode()throws Exception {
        prepare("TOP");when(catalog.activeByReferenceCode("FIXTURE")).thenThrow(new IllegalStateException("fixture offline"));
        assertThatThrownBy(()->boards.compose(user,selected)).isInstanceOf(FashionGarmentSourceException.class).hasMessageContaining("暂时无法核实").hasMessageNotContaining("颜色引用无效");
    }
    @Test void legacyOriginalWithoutStoredHashIsReadAndHashedInsteadOfBeingRejectedOrTrustedBlindly()throws Exception {
        prepare("TOP");var o=selected.garments().get(1).origin();var original=images.find(o.sourceOwner(),o.sourceAssetId(),o.sourceVersion()).orElseThrow();
        var legacy=new LocalImageAssetStore.StoredImage(original.assetId(),original.version(),original.file(),original.prompt(),original.remoteUrl(),original.createdAt(),original.mediaType(),original.source(),original.tags(),"");
        var store=spy(images);doReturn(Optional.of(legacy)).when(store).find(o.sourceOwner(),o.sourceAssetId(),o.sourceVersion());
        var service=new FashionSelectedOutfitService(store);ReflectionTestUtils.setField(service,"colorReferences",catalog);ReflectionTestUtils.setField(service,"temporaryReferences",refs);
        try(var policy=EffectiveColorContext.open(dark())){assertThat(service.compose(user,selected).bytes()).isNotEmpty();}
        verify(store,atLeastOnce()).readBytes(legacy);
    }
    private static byte[] png(Color color)throws Exception{var raster=new BufferedImage(8,12,BufferedImage.TYPE_INT_RGB);for(int y=0;y<12;y++)for(int x=0;x<8;x++)raster.setRGB(x,y,color.getRGB());var bytes=new ByteArrayOutputStream();ImageIO.write(raster,"png",bytes);return bytes.toByteArray();}
}
