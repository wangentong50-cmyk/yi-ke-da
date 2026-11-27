package com.example.ykdsummer.ai.service;

import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ImageCandidateReviewServiceTest {
    @Test void aMatchingBoardCannotHideRecoloringOfTheOriginalGarment() {
        var original = new com.example.ykdsummer.fashion.domain.FashionTryOnContract.OriginalAppearance(
                "BOTTOM", person.assetId(), 1, person.contentHash(), List.of());
        var contract = com.example.ykdsummer.fashion.domain.FashionTryOnContract.empty().withOriginalAppearances(List.of(original));
        var pinned = new ImageRenderScope.References(user, person.assetId(), 1, garment.assetId(), 1, "OUTFIT_TOP_AND_BOTTOM", contract);
        when(inspection.inspectAuditReferences(eq(List.of(output,person)), contains("原照片可见衣物"), any()))
                .thenReturn("FAIL\nMAIN_COLOR=DIFFERENT：原裤子灰蓝，生成后变白");
        var result = service.review(user, pinned, output, Duration.ofSeconds(2));
        assertThat(result.accepted()).isFalse();
        assertThat(result.pending()).isFalse();
        assertThat(result.evidence()).contains("原裤子灰蓝");
    }
    @Test void originalAppearanceReviewOutageKeepsTheImagePending() {
        var original = new com.example.ykdsummer.fashion.domain.FashionTryOnContract.OriginalAppearance(
                "BOTTOM", person.assetId(), 1, person.contentHash(), List.of());
        var contract = com.example.ykdsummer.fashion.domain.FashionTryOnContract.empty().withOriginalAppearances(List.of(original));
        when(inspection.inspectAuditReferences(eq(List.of(output,person)), contains("原照片可见衣物"), any()))
                .thenReturn(ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY);
        var result = service.review(user, new ImageRenderScope.References(user,person.assetId(),1,garment.assetId(),1,"OUTFIT_TOP_AND_BOTTOM",contract), output, Duration.ofSeconds(2));
        assertThat(result.accepted()).isFalse();assertThat(result.pending()).isTrue();
    }
    @Test void knownAttributesUseTheExistingTargetReviewAndExplicitMismatchRejects(){
        var contract=TryOnAttributeReviewTest.contract();
        var pinned=new ImageRenderScope.References(user,person.assetId(),1,garment.assetId(),1,"OUTFIT_TOP_AND_BOTTOM",contract);
        when(inspection.inspectAuditReferences(anyList(),anyString(),eq(ImageInspectionService.AuditScope.TARGET_OUTFIT),eq(contract)))
            .thenReturn("FAIL\nTOP_LENGTH=DIFFERENT：长款变成短款");
        assertThat(service.review(user,pinned,output,Duration.ofSeconds(2)).accepted()).isFalse();
        verify(inspection,times(1)).inspectAuditReferences(eq(List.of(output,garment)),anyString(),eq(ImageInspectionService.AuditScope.TARGET_OUTFIT),eq(contract));
        verify(inspection,never()).inspectAuditReferences(anyList(),anyString(),eq(ImageInspectionService.AuditScope.TARGET_OUTFIT));
        verify(inspection,times(1)).inspectAuditReferences(anyList(),anyString(),eq(ImageInspectionService.AuditScope.PERSON_SCENE));
    }
    static final String accessoryFailure="FAIL\nSHOES_ACCESSORIES=DIFFERENT：声称新增包带；FACE_HAIR=MATCH：脸相同；POSE_PROPORTIONS=MATCH：姿势相同；BACKGROUND_LIGHTING=MATCH：背景相同";
    @Test void originalBagMisreadGetsOnlyOneIndependentRecheckAndMayPassWhenEvidenceMatches() {
        when(inspection.inspectAuditReferences(anyList(),anyString(),eq(ImageInspectionService.AuditScope.PERSON_SCENE)))
            .thenReturn(accessoryFailure,"PASS\nSHOES_ACCESSORIES=MATCH：原图和结果均有同一包带与颈挂耳机");
        var r=service.review(user,refs("OUTFIT_TOP_AND_BOTTOM"),output,Duration.ofSeconds(2));
        assertThat(r.accepted()).isTrue();assertThat(r.evidence()).contains("首次依据","原图和结果");
        verify(inspection,times(2)).inspectAuditReferences(anyList(),anyString(),eq(ImageInspectionService.AuditScope.PERSON_SCENE));
    }
    @Test void actualNewBagStillFailsAfterOneRecheck() {
        when(inspection.inspectAuditReferences(anyList(),anyString(),eq(ImageInspectionService.AuditScope.PERSON_SCENE))).thenReturn(accessoryFailure);
        assertThat(service.review(user,refs("OUTFIT_TOP_AND_BOTTOM"),output,Duration.ofSeconds(2)).accepted()).isFalse();
        verify(inspection,times(2)).inspectAuditReferences(anyList(),anyString(),eq(ImageInspectionService.AuditScope.PERSON_SCENE));
    }
    @Test void disputedAccessoryWithUnavailableRecheckStaysPending() {
        when(inspection.inspectAuditReferences(anyList(),anyString(),eq(ImageInspectionService.AuditScope.PERSON_SCENE)))
            .thenReturn(accessoryFailure,ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY);
        var r=service.review(user,refs("OUTFIT_TOP_AND_BOTTOM"),output,Duration.ofSeconds(2));
        assertThat(r.accepted()).isFalse();assertThat(r.pending()).isTrue();
    }
    @Test void realPersonMismatchOrIncorrectClothesCannotTriggerAccessoryOverride() {
        assertThat(ImageCandidateReviewService.accessoryOnlyMismatch(accessoryFailure+"；INNER_LAYER_PRESERVED=DIFFERENT：内搭不同")).isFalse();
        when(inspection.inspectAuditReferences(anyList(),anyString(),eq(ImageInspectionService.AuditScope.TARGET_OUTFIT))).thenReturn("FAIL\nWrong clothes");
        when(inspection.inspectAuditReferences(anyList(),anyString(),eq(ImageInspectionService.AuditScope.PERSON_SCENE))).thenReturn(accessoryFailure);
        assertThat(service.review(user,refs("OUTFIT_TOP_AND_BOTTOM"),output,Duration.ofSeconds(2)).accepted()).isFalse();
        verify(inspection,times(1)).inspectAuditReferences(anyList(),anyString(),eq(ImageInspectionService.AuditScope.PERSON_SCENE));
    }
    @TempDir Path root;LocalImageAssetStore assets;ImageInspectionService inspection;ImageCandidateReviewService service;
    LocalImageAssetStore.StoredImage person,garment,output;String user="fixture-owner";
    @BeforeEach void setup(){assets=new LocalImageAssetStore(root);person=assets.saveIncoming(user,"person",new byte[]{1},"image/png");garment=assets.saveIncoming(user,"garment",new byte[]{2},"image/png");output=assets.saveGeneratedDetached(user,"candidate",new byte[]{3},null);inspection=mock(ImageInspectionService.class);when(inspection.inspectAuditReferences(anyList(),anyString(),any())).thenReturn("PASS");when(inspection.inspectAuditRegion(anyList(),anyDouble(),anyDouble(),anyString(),any())).thenReturn("PASS");service=new ImageCandidateReviewService(assets,inspection);}
    ImageRenderScope.References refs(String category){return new ImageRenderScope.References(user,person.assetId(),1,garment.assetId(),1,category);}
    @ParameterizedTest @ValueSource(strings={"TOP","BOTTOM","OUTERWEAR","DRESS","OUTFIT_TOP_AND_BOTTOM","OUTFIT_OUTERWEAR_AND_BOTTOM"}) void acceptedImageMustMeetItsLayerSpecificReviewContract(String category){var result=service.review(user,refs(category),output,Duration.ofSeconds(2));assertThat(result.accepted()).isTrue();
        verify(inspection).inspectAuditReferences(eq(List.of(output,garment)),anyString(),eq(category.startsWith("OUTFIT_")?ImageInspectionService.AuditScope.TARGET_OUTFIT:ImageInspectionService.AuditScope.TARGET_GARMENT));
        if(category.equals("BOTTOM"))verify(inspection).inspectAuditRegion(eq(List.of(output,person)),eq(0d),eq(.60d),anyString(),eq(ImageInspectionService.AuditScope.PRESERVED_UPPER));
        if(category.equals("TOP"))verify(inspection).inspectAuditRegion(eq(List.of(output,person)),eq(.58d),eq(1d),anyString(),eq(ImageInspectionService.AuditScope.PRESERVED_BOTTOM));
        if(category.equals("OUTERWEAR"))verify(inspection).inspectAuditReferences(eq(List.of(output,person)),anyString(),eq(ImageInspectionService.AuditScope.PRESERVED_INNER_BOTTOM));
        if(category.equals("OUTFIT_OUTERWEAR_AND_BOTTOM"))verify(inspection).inspectAuditReferences(eq(List.of(output,person,garment)),anyString(),eq(ImageInspectionService.AuditScope.PERSON_SCENE_KEEP_INNER));
    }
    @Test void failedPersonPreservationCannotBeOverruledByCorrectClothes(){when(inspection.inspectAuditReferences(anyList(),anyString(),eq(ImageInspectionService.AuditScope.PERSON_SCENE))).thenReturn("FAIL\nDifferent person");var r=service.review(user,refs("OUTFIT_TOP_AND_BOTTOM"),output,Duration.ofSeconds(2));assertThat(r.accepted()).isFalse();assertThat(r.pending()).isFalse();}
    @Test void changingTheUnselectedHalfFailsSinglePieceReview(){when(inspection.inspectAuditRegion(anyList(),anyDouble(),anyDouble(),anyString(),any())).thenReturn("FAIL\nOther garment changed");assertThat(service.review(user,refs("TOP"),output,Duration.ofSeconds(2)).accepted()).isFalse();}
    @Test void visionOutageKeepsCandidatePendingInsteadOfCallingItWrong(){when(inspection.inspectAuditReferences(anyList(),anyString(),any())).thenThrow(new IllegalStateException("fixture outage"));var r=service.review(user,refs("TOP"),output,Duration.ofSeconds(2));assertThat(r.pending()).isTrue();assertThat(r.accepted()).isFalse();}
    @Test void foreignReferenceOwnerIsRejectedBeforeVision(){var r=service.review("other",refs("TOP"),output,Duration.ofSeconds(2));assertThat(r.accepted()).isFalse();verifyNoInteractions(inspection);}
    @Test void exhaustedReviewBudgetDoesNotStartAnyVisionCalls(){var r=service.review(user,refs("TOP"),output,Duration.ZERO);assertThat(r.pending()).isTrue();verifyNoInteractions(inspection);}
    @Test void personAuditSeesGarmentReferenceToDistinguishProductCharmsFromUnrelatedAccessories(){
        assertThat(service.review(user,refs("OUTFIT_TOP_AND_BOTTOM"),output,Duration.ofSeconds(2)).accepted()).isTrue();
        verify(inspection).inspectAuditReferences(eq(List.of(output,person,garment)),contains("允许随换装出现"),eq(ImageInspectionService.AuditScope.PERSON_SCENE));
        assertThat(ImageInspectionService.personAccessoryBoundary()).contains("两张参考均不存在的新配饰仍须拒绝","鞋只比较");
    }
}
