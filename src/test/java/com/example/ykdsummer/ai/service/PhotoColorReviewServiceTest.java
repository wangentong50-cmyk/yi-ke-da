package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.fashion.domain.FashionColorTaxonomy;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class PhotoColorReviewServiceTest {
    @Test void neutralShadowsDoNotInventAConflictOnBlackFabric()throws Exception{
        var image=new java.awt.image.BufferedImage(100,100,java.awt.image.BufferedImage.TYPE_INT_RGB);for(int y=0;y<100;y++)for(int x=0;x<100;x++)image.setRGB(x,y,x<30?0x1d1d1f:x<38?0x343436:0x474749);var bytes=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(image,"png",bytes);
        when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)))).thenReturn(response("BLACK","VALID",true,List.of("WHITE","RED"),List.of()));var g=run(bytes.toByteArray(),garment("BLACK","STRIPED",LEFT)).getFirst();assertThat(g.evidence().pending()).isFalse();assertThat(g.color()).isEqualTo("BLACK");
    }

    @Test void completeJsonFenceIsRecoveredWithoutAnotherSupplierCall()throws Exception{
        when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)))).thenReturn("```json\n"+response("BURGUNDY","VALID",true,List.of(),List.of())+"\n```");var g=run(photo("#80394D","#80394D"),garment("RED","SOLID",LEFT)).getFirst();assertThat(g.evidence().pending()).isFalse();assertThat(g.evidence().colorReview().path("formatRecovered").asBoolean()).isTrue();verify(inspection,times(1)).inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),any());
    }
    @Test void malformedStructureGetsOneBoundedRecoveryAndKeepsItsOwnAnchor()throws Exception{
        when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),any())).thenReturn("not JSON",response("BURGUNDY","VALID",true,List.of(),List.of()));var g=run(photo("#80394D","#80394D"),garment("RED","SOLID",LEFT)).getFirst();assertThat(g.color()).isEqualTo("BURGUNDY");assertThat(g.evidence().colorReview().path("structureRetryCount").asInt()).isEqualTo(1);verify(inspection,times(2)).inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)));
    }
    @Test void duplicateKeysAndWrongAnchorsCannotBeSilentlyRepaired()throws Exception{
        when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),any())).thenReturn("{\"reviews\":[],\"reviews\":[]}",response("BURGUNDY","VALID",true,List.of(),List.of()).replace("garment-1","other-anchor"));var g=run(photo("#80394D","#80394D"),garment("RED","SOLID",LEFT)).getFirst();assertThat(g.evidence().pending()).isTrue();assertThat(PhotoColorReviewService.technicalFailure(g)).isTrue();assertThat(g.color()).isNotEqualTo("BURGUNDY");verify(inspection,org.mockito.Mockito.atMost(3)).inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),any());
    }

    @TempDir Path directory;
    ObjectMapper json=new ObjectMapper();
    ImageInspectionService inspection;
    PhotoColorReviewService service;
    LocalImageAssetStore store;
    static final List<List<Double>> LEFT=List.of(List.of(.08,.1),List.of(.40,.1),List.of(.40,.8),List.of(.08,.8));
    static final List<List<Double>> RIGHT=List.of(List.of(.60,.1),List.of(.90,.1),List.of(.90,.8),List.of(.60,.8));
    com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder.Scope budgetScope;
    @org.junit.jupiter.api.AfterEach void closeBudget(){budgetScope.close();}
    @BeforeEach void setup(){budgetScope=com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder.open(new com.example.ykdsummer.ai.orchestration.AgentExecutionBudget(10,10));inspection=mock(ImageInspectionService.class);service=new PhotoColorReviewService(inspection,json);store=new LocalImageAssetStore(directory);}
    static Stream<String> colors(){return FashionColorTaxonomy.shades().keySet().stream();}
    static byte[] photo(String left,String right)throws Exception{var image=new BufferedImage(160,160,BufferedImage.TYPE_INT_RGB);for(int y=0;y<160;y++)for(int x=0;x<160;x++)image.setRGB(x,y,Integer.parseInt((x<80?left:right).substring(1),16));var out=new ByteArrayOutputStream();ImageIO.write(image,"png",out);return out.toByteArray();}
    static TemporaryGarmentImageAnalyzer.Garment garment(String color,String pattern,List<List<Double>> polygon){var e=new PhotoGarmentEvidence(color,"TOP","LOOSE","T恤",BigDecimal.ONE,BigDecimal.ONE,polygon,"MODEL_PROPOSED_REGION",null,"NEEDS_CONFIRMATION","待取色","UNRESOLVED");return new TemporaryGarmentImageAnalyzer.Garment("garment-1","TOP",color,pattern,"上衣","左侧",BigDecimal.ONE,"LOOSE",BigDecimal.ONE,e);}
    String response(String color,String region,boolean base,List<String> secondary,List<List<Double>> polygon)throws Exception{var root=json.createObjectNode();var r=root.putArray("reviews").addObject();r.put("anchorId","garment-1").put("regionDecision",region).put("regionConfidence",.96).put("representativeBase",base).put("colorDecision","CONFIRMED").put("primaryColor",color).put("colorConfidence",.94).put("note","原图中该区域是上衣布料");r.set("secondaryColors",json.valueToTree(secondary));r.set("polygon",json.valueToTree(polygon));return root.toString();}
    List<TemporaryGarmentImageAnalyzer.Garment> run(byte[] bytes,TemporaryGarmentImageAnalyzer.Garment g){var image=store.saveIncoming("u","garment",bytes,"image/png");var observed=PhotoPixelColorObserver.observe(bytes,image.contentHash(),g,false);return service.review("u",image,image.contentHash(),bytes,List.of(observed));}

    @ParameterizedTest @MethodSource("colors") void everyPaletteShadeCanBeRefinedFromItsCoarseFamily(String code)throws Exception{
        String hex=FashionColorTaxonomy.hex(code),family=FashionColorTaxonomy.family(code);
        when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)))).thenReturn(response(code,"VALID",true,List.of(),List.of()));
        var g=run(photo(hex,hex),garment(family,"SOLID",LEFT)).getFirst();
        assertThat(g.color()).isEqualTo(code);assertThat(g.evidence().state()).isEqualTo("READY");
        assertThat(g.evidence().visionColor()).isEqualTo(family);assertThat(g.evidence().colorReview().path("status").asText()).isEqualTo("ACCEPTED_FINE");
        assertThat(g.evidence().colorReview().path("repairCount").asInt()).isZero();assertThat(g.fit()).isEqualTo("LOOSE");
        verify(inspection,times(1)).inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)));
    }
    @Test void wrongBrownBackgroundIsCorrectedOnceAndResampledFromOriginal()throws Exception{
        when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)))).thenReturn(response("BURGUNDY","REPLACE",true,List.of(),RIGHT),response("BURGUNDY","VALID",true,List.of(),List.of()));
        var g=run(photo(FashionColorTaxonomy.hex("BROWN"),FashionColorTaxonomy.hex("BURGUNDY")),garment("RED","SOLID",LEFT)).getFirst();
        assertThat(g.color()).isEqualTo("BURGUNDY");assertThat(g.evidence().pending()).isFalse();assertThat(g.evidence().polygon()).isEqualTo(RIGHT);
        var r=g.evidence().colorReview();assertThat(r.path("initialPixels").path("observedNearestCode").asText()).isEqualTo("BROWN");assertThat(r.path("resampledPixels").path("observedNearestCode").asText()).isEqualTo("BURGUNDY");assertThat(r.path("repairCount").asInt()).isEqualTo(1);
        assertThat(g.evidence().regionSource()).isEqualTo("MODEL_REVIEWED_REGION");verify(inspection,times(2)).inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)));
    }
    @Test void failedRepairDoesNotApproveUncomputedPixelsOrLoop()throws Exception{
        when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)))).thenReturn(response("BLUE","REPLACE",true,List.of(),RIGHT));
        var g=run(photo(FashionColorTaxonomy.hex("BROWN"),FashionColorTaxonomy.hex("BROWN")),garment("BLUE","SOLID",LEFT)).getFirst();assertThat(g.evidence().pending()).isTrue();assertThat(g.evidence().colorReview().path("reviewCount").asInt()).isBetween(1,3);assertThat(g.evidence().pixels().path("observedNearestCode").asText()).isEqualTo("BROWN");verify(inspection,org.mockito.Mockito.atMost(3)).inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)));
    }
    @Test void blackWhitePrintedShirtRetainsBaseAuxiliariesAndPatternWithoutFalseConflict()throws Exception{
        when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)))).thenReturn(response("BLACK","VALID",true,List.of("WHITE","RED"),List.of()));var g=run(photo(FashionColorTaxonomy.hex("BLACK"),FashionColorTaxonomy.hex("WHITE")),garment("MULTICOLOR","PRINTED",LEFT)).getFirst();assertThat(g.color()).isEqualTo("BLACK");assertThat(g.pattern()).isEqualTo("PRINTED");assertThat(g.evidence().pending()).isFalse();assertThat(g.evidence().colorReview().path("effectiveSecondaryColors")).isEqualTo(json.valueToTree(List.of("WHITE","RED")));
    }
    @Test void logoPatchCannotBecomeWholeGarmentPrimary()throws Exception{
        when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)))).thenReturn(response("BLACK","VALID",false,List.of("WHITE","RED"),List.of()));var g=run(photo(FashionColorTaxonomy.hex("RED"),FashionColorTaxonomy.hex("BLACK")),garment("MULTICOLOR","PRINTED",LEFT)).getFirst();assertThat(g.color()).isEqualTo("BLACK");assertThat(g.evidence().colorReview().path("status").asText()).isEqualTo("ACCEPTED_FAMILY");assertThat(g.evidence().colorReview().path("partialPalette").asBoolean()).isTrue();
    }
    @Test void unclearFineColorFallsBackToFamilyRatherThanInventingShade()throws Exception{
        when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)))).thenReturn(response("RED","VALID",false,List.of(),List.of()));var g=run(photo(FashionColorTaxonomy.hex("BURGUNDY"),FashionColorTaxonomy.hex("BURGUNDY")),garment("RED","SOLID",LEFT)).getFirst();assertThat(g.color()).isEqualTo("RED");assertThat(g.evidence().colorReview().path("status").asText()).isEqualTo("ACCEPTED_FAMILY");
        assertThat(TemporaryGarmentImageAnalyzer.fineColorCheck(g,"找酒红裤子搭配这个上衣").evidence().pending()).isFalse();assertThat(TemporaryGarmentImageAnalyzer.fineColorCheck(g,"用这件酒红上衣搭裤子").evidence().pending()).isTrue();
    }
    @Test void materiallyDifferentFineShadesWithinSameFamilyNeedConfirmation()throws Exception{
        when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)))).thenReturn(response("BRIGHT_RED","VALID",true,List.of(),List.of()));var g=run(photo(FashionColorTaxonomy.hex("BURGUNDY"),FashionColorTaxonomy.hex("BURGUNDY")),garment("RED","SOLID",LEFT)).getFirst();assertThat(g.evidence().pending()).isTrue();assertThat(g.evidence().reason()).contains("细色");
    }
    @Test void correctedVisualCyanCanResolveInitialBlueDisagreement()throws Exception{
        when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)))).thenReturn(response("CYAN","VALID",true,List.of(),List.of()));var g=run(photo(FashionColorTaxonomy.hex("CYAN"),FashionColorTaxonomy.hex("CYAN")),garment("BLUE","SOLID",LEFT)).getFirst();assertThat(g.color()).isEqualTo("CYAN");assertThat(g.evidence().visionColor()).isEqualTo("BLUE");assertThat(g.evidence().pending()).isFalse();
    }
    @Test void regionUncertaintyCannotBeOverriddenByColorConfidence()throws Exception{
        when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)))).thenReturn(response("BLUE","UNCERTAIN",true,List.of(),List.of()));assertThat(run(photo(FashionColorTaxonomy.hex("BLUE"),FashionColorTaxonomy.hex("BLUE")),garment("BLUE","SOLID",LEFT)).getFirst().evidence().pending()).isTrue();
    }
    @Test void malformedMissingDuplicateAndForeignIdsNeverBecomeReady()throws Exception{
        var valid=json.readTree(response("BLUE","VALID",true,List.of(),List.of()));var duplicate=valid.deepCopy();((com.fasterxml.jackson.databind.node.ArrayNode)duplicate.path("reviews")).add(valid.path("reviews").get(0));
        for(String raw:List.of("broken","{\"reviews\":[]}",valid.toString().replace("garment-1","foreign"),duplicate.toString(),valid+" {}",valid.toString().replace("\"regionDecision\":\"VALID\"","\"regionDecision\":\"UNCERTAIN\",\"regionDecision\":\"VALID\""),ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY)){
            service=new PhotoColorReviewService(inspection,json);when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)))).thenReturn(raw);var g=run(photo(FashionColorTaxonomy.hex("BLUE"),FashionColorTaxonomy.hex("BLUE")),garment("BLUE","SOLID",LEFT)).getFirst();assertThat(g.evidence().pending()).as(raw).isTrue();assertThat(g.evidence().polygon()).isEqualTo(LEFT);
        }
    }
    @Test void invalidRepairPolygonIsNotApplied()throws Exception{
        when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)))).thenReturn(response("BLUE","REPLACE",true,List.of(),List.of(List.of(0d,0d),List.of(1d,0d),List.of(1d,1d),List.of(0d,1d))));var g=run(photo(FashionColorTaxonomy.hex("BLUE"),FashionColorTaxonomy.hex("BLUE")),garment("BLUE","SOLID",LEFT)).getFirst();assertThat(g.evidence().pending()).isTrue();assertThat(g.evidence().polygon()).isEqualTo(LEFT);
    }
    @Test void reviewNeverResolvesCategoryByColorAlone()throws Exception{
        when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)))).thenReturn(response("BLUE","VALID",true,List.of(),List.of()));var g=garment("BLUE","SOLID",LEFT);var e=g.evidence();e=new PhotoGarmentEvidence(e.visionColor(),e.visionCategory(),e.visionFit(),e.subCategory(),e.colorConfidence(),new BigDecimal(".4"),e.polygon(),e.regionSource(),null,e.state(),e.reason(),e.effectiveSource());g=new TemporaryGarmentImageAnalyzer.Garment(g.anchorId(),g.category(),g.color(),g.pattern(),g.visibleDescription(),g.region(),g.confidence(),g.fit(),g.fitConfidence(),e);var reviewed=run(photo(FashionColorTaxonomy.hex("BLUE"),FashionColorTaxonomy.hex("BLUE")),g).getFirst();assertThat(reviewed.evidence().confirmationFields()).containsExactly("CATEGORY");
    }
    @Test void cacheDoesNotRepeatReviewAndExplicitRetryInvalidatesIt()throws Exception{
        byte[] bytes=photo(FashionColorTaxonomy.hex("BURGUNDY"),FashionColorTaxonomy.hex("BURGUNDY"));var image=store.saveIncoming("u","garment",bytes,"image/png");var observed=PhotoPixelColorObserver.observe(bytes,image.contentHash(),garment("RED","SOLID",LEFT),false);when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)))).thenReturn(response("BURGUNDY","VALID",true,List.of(),List.of()));
        service.review("u",image,image.contentHash(),bytes,List.of(observed));service.review("u",image,image.contentHash(),bytes,List.of(observed));verify(inspection,times(1)).inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)));service.invalidate("u",image.assetId(),image.version());service.review("u",image,image.contentHash(),bytes,List.of(observed));verify(inspection,times(2)).inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)));
    }
    @Test void sameBytesUnderNewAssetRequireReviewBoundToTheNewAsset()throws Exception{
        byte[] bytes=photo(FashionColorTaxonomy.hex("BURGUNDY"),FashionColorTaxonomy.hex("BURGUNDY"));
        var first=store.saveIncoming("u","one",bytes,"image/png");
        var second=store.saveIncoming("u","two",bytes,"image/png");
        assertThat(first.assetId()).isNotEqualTo(second.assetId());
        when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)))).thenReturn(response("BURGUNDY","VALID",true,List.of(),List.of()));
        var original=PhotoPixelColorObserver.observe(bytes,first.contentHash(),garment("RED","SOLID",LEFT),false);
        var firstReviewed=service.review("u",first,first.contentHash(),bytes,List.of(original)).getFirst();
        assertThat(firstReviewed.evidence().colorReview().path("sourceAssetId").asText()).isEqualTo(first.assetId());
        var secondReviewed=service.review("u",second,second.contentHash(),bytes,List.of(firstReviewed)).getFirst();
        assertThat(secondReviewed.evidence().colorReview().path("sourceAssetId").asText()).isEqualTo(second.assetId());
        verify(inspection,times(2)).inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)));
    }
    @Test void ignoredAndUserConfirmedGarmentsDoNotReenterReview()throws Exception{
        byte[] bytes=photo(FashionColorTaxonomy.hex("BLUE"),FashionColorTaxonomy.hex("BLUE"));var image=store.saveIncoming("u","garment",bytes,"image/png");var g=garment("BLUE","SOLID",LEFT);var user=new TemporaryGarmentImageAnalyzer.Garment(g.anchorId(),g.category(),"PINK",g.pattern(),g.visibleDescription(),g.region(),g.confidence(),g.fit(),g.fitConfidence(),g.evidence().decided("USER_CONFIRMED","用户确认"));assertThat(service.review("u",image,image.contentHash(),bytes,List.of(user))).containsExactly(user);var ignored=PhotoGarmentTargetSelector.select(List.of(g, new TemporaryGarmentImageAnalyzer.Garment("pants","BOTTOM","BLUE","SOLID","","",BigDecimal.ONE,"UNKNOWN",BigDecimal.ZERO,g.evidence())),"搭配这条裤子").getFirst();assertThat(service.review("u",image,image.contentHash(),bytes,List.of(ignored))).containsExactly(ignored);verifyNoInteractions(inspection);
    }
    @Test void damagedOriginalNeverMakesSupplierCall()throws Exception{
        var image=store.saveIncoming("u","bad",new byte[]{1,2},"image/png");var g=service.review("u",image,image.contentHash(),null,List.of(garment("BLUE","SOLID",LEFT))).getFirst();assertThat(g.evidence().pending()).isTrue();assertThat(g.evidence().colorReview().path("reviewCount").asInt()).isZero();verifyNoInteractions(inspection);
    }
    @Test void redAliasNormalizesWithoutPretendingToBeSeparateCalibratedShade(){assertThat(TemporaryGarmentImageAnalyzer.colorCode("赤红色")).isEqualTo("BRIGHT_RED");}
    @Test void explicitSourceColorIsNotSilentlyOverriddenBySuccessfulReview()throws Exception{
        when(inspection.inspectGarmentColorRegions(any(),anyString(),anyList(),anyString(),eq(java.time.Duration.ofSeconds(35)))).thenReturn(response("BURGUNDY","VALID",true,List.of(),List.of()));var g=run(photo("#80394D","#80394D"),garment("RED","SOLID",LEFT)).getFirst();assertThat(TemporaryGarmentImageAnalyzer.fineColorCheck(g,"用这件赤红上衣搭配裤子").evidence().pending()).isTrue();assertThat(TemporaryGarmentImageAnalyzer.fineColorCheck(g,"用这件红色上衣搭配裤子").evidence().pending()).isFalse();assertThat(TemporaryGarmentImageAnalyzer.fineColorCheck(g,"用这件上衣找大红裤子").evidence().pending()).isFalse();
    }
}
