package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.common.security.OpaqueUserKey;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StorefrontQuotedCompanionSearchTest {
    @TempDir Path root;
    LocalImageAssetStore images;TemporaryGarmentReferenceStore refs;FashionSelectedOutfitStore outfits;
    FashionDatasetCandidateService catalog;FashionExternalCompanionRecommendationService companions;FashionOutfitRetrievalService retrieval;
    FashionExternalOutfitPageStore pages;ToolArtifactCollector artifacts;StorefrontQuotedOutfitService service;byte[] png;
    @BeforeEach void setup()throws Exception{
        var bytes=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(20,30,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",bytes);png=bytes.toByteArray();
        images=new LocalImageAssetStore(root);refs=new TemporaryGarmentReferenceStore();outfits=new FashionSelectedOutfitStore();catalog=mock(FashionDatasetCandidateService.class);
        companions=mock(FashionExternalCompanionRecommendationService.class);retrieval=mock(FashionOutfitRetrievalService.class);pages=new FashionExternalOutfitPageStore((JdbcTemplate)null,new ObjectMapper());artifacts=new ToolArtifactCollector();artifacts.begin("user");
        var boards=new FashionSelectedOutfitService(images);ReflectionTestUtils.setField(boards,"temporaryReferences",refs);
        service=new StorefrontQuotedOutfitService(mock(JdbcTemplate.class),new ObjectMapper(),images,refs,catalog,outfits,boards,artifacts);
        var prefs=mock(FashionRecommendationPreferences.class);when(prefs.forUser("user")).thenReturn(List.of());when(prefs.excludedForUser("user")).thenReturn(Set.of());
        ReflectionTestUtils.setField(service,"preferences",prefs);ReflectionTestUtils.setField(service,"companions",companions);ReflectionTestUtils.setField(service,"retrieval",retrieval);ReflectionTestUtils.setField(service,"pages",pages);
        when(retrieval.current(any(),any(),any())).thenReturn(Optional.of(mock(FashionReferenceGarment.class)));
    }
    FashionExternalCandidate candidate(String role,String id){
        byte[] pixels;try{var bitmap=new java.awt.image.BufferedImage(20,30,java.awt.image.BufferedImage.TYPE_INT_RGB);var graphics=bitmap.createGraphics();graphics.setColor(new java.awt.Color(id.hashCode()&0xffffff));graphics.fillRect(0,0,20,30);graphics.dispose();var bytes=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(bitmap,"png",bytes);pixels=bytes.toByteArray();}catch(java.io.IOException invalid){throw new IllegalStateException(invalid);}
        var image=images.saveIncoming(FashionReferenceImportService.PUBLIC_ASSET_OWNER,id,pixels,"image/png");
        var c=mock(FashionExternalCandidate.class);when(c.candidateCode()).thenReturn(id);when(c.displayName()).thenReturn(id);when(c.categoryCode()).thenReturn(role);when(c.subCategoryCode()).thenReturn(role.equals("TOP")?"POLO":"PANTS");when(c.colorPrimary()).thenReturn(role.equals("TOP")?"LIGHT_BLUE":"BLACK");when(c.imageAssetId()).thenReturn(image.assetId());when(c.imageAssetVersion()).thenReturn(image.version());when(c.imageSha256()).thenReturn(image.contentHash());when(catalog.findByCandidateCode(id)).thenReturn(Optional.of(c));return c;
    }
    FashionSelectedOutfitStore.Garment garment(FashionExternalCandidate c){return new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,c.candidateCode(),c.displayName(),c.categoryCode(),c.subCategoryCode(),c.colorPrimary(),FashionReferenceImportService.PUBLIC_ASSET_OWNER,c.imageAssetId(),c.imageAssetVersion());}
    static Stream<Arguments> matrix(){return Stream.of("CATALOG_ITEM","RESULT_IMAGE","OUTFIT_BOARD","OWN_PHOTO").flatMap(kind->Stream.of("TOP","BOTTOM").flatMap(role->Stream.of("FIRST","REFINE","NEXT_BATCH","SEEN_TASK_CONTINUE","MODEL_FALSE_PERMISSION","VERIFIED_PERMISSION").map(action->Arguments.of(kind,role,action))));}
    @ParameterizedTest @MethodSource("matrix")
    void realBoardsKeepTheOriginalAcrossQuoteKindsSlotsAndContinuation(String kind,String role,String action){
        var original=candidate(role,"DATASET-original-1");var fixed=garment(original);String other=role.equals("TOP")?"BOTTOM":"TOP";
        var old=candidate(other,"DATASET-old-1");var fresh=candidate(other,"DATASET-new-1");var candidates=List.of(old,fresh);
        List<TemporaryGarmentReferenceStore.Reference> own=List.of();
        if(kind.equals("OWN_PHOTO")){
            var photo=images.saveIncoming("user","original photo",png,"image/png");
            refs.remember("user",new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,"v1",OpaqueUserKey.from("user"),"upload",photo.assetId(),photo.version(),photo.contentHash(),"",List.of(new TemporaryGarmentImageAnalyzer.Garment("own",role,"LIGHT_BLUE","SOLID","原照片衣物","",new BigDecimal(".95")))));
            own=refs.active("user",images);var ref=own.getFirst();
            fixed=new FashionSelectedOutfitStore.Garment("TEMPORARY_UPLOAD",0,"","原照片衣物",role,role,"LIGHT_BLUE","user",photo.assetId(),photo.version(),new FashionSelectedOutfitStore.GarmentOrigin(ref.id(),"", "user",photo.assetId(),photo.version(),photo.contentHash(),photo.contentHash()));
            var prep=mock(TemporaryGarmentCutoutPreparationService.class);when(prep.awaitReady(eq("user"),eq(ref),any())).thenReturn(new TemporaryGarmentCutoutPreparationService.Preparation(TemporaryGarmentCutoutPreparationService.Status.READY,png,Instant.now(),Instant.now().plusSeconds(600),"ready"));ReflectionTestUtils.setField(service,"preparation",prep);
            var result=mock(FashionDatasetSearchResult.class);when(result.candidates()).thenReturn(candidates);when(catalog.searchForStyling(any(),anyString(),anyList(),anySet())).thenReturn(result);
        }else{
            var result=mock(FashionExternalCompanionRecommendationResult.class);when(result.options()).thenReturn(candidates.stream().map(c->new FashionExternalCompanionRecommendationResult.Option(1,c,1,false,List.of())).toList());
            when(companions.qualifiedPoolForAnchor(eq("user"),eq(original),eq(other),any(),anyInt(),anySet(),any(),anyList())).thenReturn(result);
        }
        var predicate=action.equals("REFINE")?List.of(new FashionQueryPredicate(FashionQueryPredicate.Attribute.LENGTH,FashionQueryPredicate.Polarity.INCLUDE,other.equals("BOTTOM")?"FULL_LENGTH":"REGULAR",FashionQueryPredicate.Strength.HARD,"用户追加长度")):List.<FashionQueryPredicate>of();
        var requirement=new FashionGarmentRequirement(other,other,"",predicate);
        var preserved=new FashionPreservedGarment(role,kind.equals("OWN_PHOTO")?"OWN_PHOTO":"QUOTED",kind.equals("OWN_PHOTO")?own.getFirst().id():"quoted:0","");
        var conditions=new LlmToolRoutePlanner.Constraints("",Set.of(),Set.of(),List.of(),List.of(requirement),List.of(preserved));
        var task=new GarmentTaskContract("task",action.equals("FIRST")?1:2,"user","journey","request",List.of(fixed),conditions);
        if(Set.of("SEEN_TASK_CONTINUE","MODEL_FALSE_PERMISSION","VERIFIED_PERMISSION").contains(action))task=task.withShown(List.of(old.candidateCode()));
        var quote=new QuotedImageContext.Image(kind,"quote",1,"hash","","source","","user","journey","找另一部位",kind.equals("OWN_PHOTO")?List.of():List.of(fixed),own);
        var plan=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of("search_quoted_companions"),"","COMPANION_SEARCH",action.equals("NEXT_BATCH")?"MORE_OPTIONS":"SEARCH_EXTERNAL_CANDIDATES",Set.of(),List.of(),"EXTERNAL_CANDIDATE",other,conditions,List.of(),false,1);
        outfits.open("user","previous","QUOTED_COMPANION",List.of(new FashionSelectedOutfitStore.Option(1,List.of(fixed,garment(old)),"old","",List.of())));
        if(action.equals("VERIFIED_PERMISSION")){
            var jdbc=(JdbcTemplate)ReflectionTestUtils.getField(service,"jdbc");
            when(jdbc.query(contains("fashion_visual_guide_state"),any(org.springframework.jdbc.core.RowMapper.class),eq("journey"),eq("user"),eq("request")))
                .thenReturn(List.of("{\"query\":{\"category\":\""+other+"\"},\"asked\":[\"ALLOW_SEEN\"]}"));
        }
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var context=GarmentTaskContext.open();var q=QuotedImageContext.open(quote);var session=AgentSessionContext.open(new AgentSessionContext.Snapshot("user","","request","",plan))){
            GarmentTaskContext.bind(task);String reply=service.searchCompanions(3,action.equals("MODEL_FALSE_PERMISSION"));assertThat(reply).contains("保留","搭配");
            var page=outfits.current("user").orElseThrow();assertThat(page.recommendationId()).startsWith("gt:").hasSizeLessThanOrEqualTo(64);assertThat(pages.find("user",page.recommendationId())).isEqualTo(page.options());
            assertThat(page.options()).hasSize(Set.of("NEXT_BATCH","SEEN_TASK_CONTINUE","MODEL_FALSE_PERMISSION").contains(action)?1:2);for(var option:page.options())task.verify(option);
            if(Set.of("NEXT_BATCH","SEEN_TASK_CONTINUE","MODEL_FALSE_PERMISSION").contains(action))assertThat(page.options().getFirst().garments().stream().map(FashionSelectedOutfitStore.Garment::candidateCode)).contains(fresh.candidateCode()).doesNotContain(old.candidateCode());
            assertThat(artifacts.artifactSnapshot()).hasSize(page.options().size()).allSatisfy(a->{assertThat(a.bytes().length).isGreaterThan(100);assertThat(a.selectionAction().type()).isEqualTo("EXTERNAL_OUTFIT");});
            verify(retrieval,atLeastOnce()).current(any(),eq(requirement),anyList());
        }
    }
    @Test void savedSeenPermissionRequiresExplicitMarkerAndMatchingTarget()throws Exception{
        var json=new ObjectMapper();
        assertThat(StorefrontQuotedOutfitService.seenPermissionMatches(json.readTree("{\"query\":{\"category\":\"TOP\"},\"asked\":[\"ALLOW_SEEN\"]}"),"TOP")).isTrue();
        assertThat(StorefrontQuotedOutfitService.seenPermissionMatches(json.readTree("{\"query\":{\"category\":\"BOTTOM\"},\"asked\":[\"ALLOW_SEEN\"]}"),"TOP")).isFalse();
        assertThat(StorefrontQuotedOutfitService.seenPermissionMatches(json.readTree("{\"query\":{\"category\":\"TOP\"},\"asked\":[]}"),"TOP")).isFalse();
    }
    @Test void noTaskNeverTouchesTheCurrentSelection(){
        var before=outfits.current("user");try(var owner=RecommendationPreferenceContext.open("user","journey","request");var scope=GarmentTaskContext.open()){
            assertThatThrownBy(()->service.searchCompanions(3,false)).hasMessageContaining("缺少已验证");assertThat(outfits.current("user")).isEqualTo(before);assertThat(artifacts.hasArtifacts()).isFalse();verifyNoInteractions(companions,retrieval);
        }
    }
    @Test void technicalFailureOffersRetryAndOnlyARealZeroHitOffersIncludingSeenItems(){
        var c=new LlmToolRoutePlanner.Constraints("PANTS",Set.of(),Set.of(),List.of(),List.of(new FashionGarmentRequirement("BOTTOM","PANTS","裤子",List.of())));
        var task=new GarmentTaskContract("task",1,"user","journey","request",List.of(garment(candidate("TOP","DATASET-source-1"))),c);
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var scope=GarmentTaskContext.open()){
            GarmentTaskContext.bind(task);assertThat(service.taskActions(true).getFirst().id()).startsWith("GARMENT_RETRY|");
            GarmentTaskContext.noQualifiedTarget();assertThat(service.taskActions(true).getFirst().id()).startsWith("GARMENT_REVIEW|");
            GarmentTaskContext.noQualifiedTarget(true);assertThat(service.taskActions(true)).isEmpty();
            GarmentTaskContext.delivered();assertThat(service.taskActions(false).getFirst().id()).startsWith("GARMENT_MORE|");
        }
    }
    @ParameterizedTest @ValueSource(strings={"NO_TARGET","RENDER_FAILED"})
    void emptyOrFailedRenderingKeepsLastGoodPageAndNeverPublishesWrongItems(String failure){
        var original=candidate("TOP","DATASET-original-1");var fresh=candidate("BOTTOM","DATASET-new-1");var fixed=garment(original);
        var conditions=new LlmToolRoutePlanner.Constraints("PANTS",Set.of(),Set.of(),List.of(),List.of(new FashionGarmentRequirement("BOTTOM","PANTS","裤子",List.of())),List.of(new FashionPreservedGarment("TOP","QUOTED","quoted:0","")));
        var task=new GarmentTaskContract("task",1,"user","journey","request",List.of(fixed),conditions);
        var response=mock(FashionExternalCompanionRecommendationResult.class);when(response.options()).thenReturn(failure.equals("NO_TARGET")?List.of():List.of(new FashionExternalCompanionRecommendationResult.Option(1,fresh,1,false,List.of())));
        when(companions.qualifiedPoolForAnchor(anyString(),any(),anyString(),any(),anyInt(),anySet(),any(),anyList())).thenReturn(response);
        var old=new FashionSelectedOutfitStore.Option(1,List.of(fixed,garment(fresh)),"previous","",List.of());outfits.open("user","previous","QUOTED_COMPANION",List.of(old));var before=outfits.current("user").orElseThrow();
        if(failure.equals("RENDER_FAILED")){var board=mock(FashionSelectedOutfitService.class);when(board.composeTransientAll(anyList())).thenThrow(new IllegalStateException("render failed"));ReflectionTestUtils.setField(service,"boards",board);}
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var context=GarmentTaskContext.open()){
            GarmentTaskContext.bind(task);
            if(failure.equals("NO_TARGET"))assertThat(service.searchCompanions(3,false)).contains("原衣物已保留","没有符合条件");else assertThatThrownBy(()->service.searchCompanions(3,false)).hasMessageContaining("render failed");
            assertThat(outfits.current("user")).contains(before);assertThat(artifacts.hasArtifacts()).isFalse();
        }
    }
}
