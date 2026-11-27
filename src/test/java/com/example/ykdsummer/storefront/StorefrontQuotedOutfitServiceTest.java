package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.common.security.OpaqueUserKey;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StorefrontQuotedOutfitServiceTest {
    @TempDir Path root;
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    LocalImageAssetStore images;TemporaryGarmentReferenceStore refs;FashionSelectedOutfitStore outfits;
    FashionDatasetCandidateService catalog;ToolArtifactCollector artifacts;TemporaryGarmentCutoutPreparationService preparation;
    FashionSelectedOutfitTryOnService tryOn;LlmToolRoutePlanner planner;StorefrontQuotedOutfitService service;
    TemporaryGarmentReferenceStore.Reference own;FashionSelectedOutfitStore.Garment pants;byte[] png;
    @BeforeEach void setup()throws Exception{
        var out=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(24,36,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",out);png=out.toByteArray();
        images=new LocalImageAssetStore(root);refs=new TemporaryGarmentReferenceStore();outfits=new FashionSelectedOutfitStore();catalog=mock(FashionDatasetCandidateService.class);artifacts=new ToolArtifactCollector();preparation=mock(TemporaryGarmentCutoutPreparationService.class);tryOn=mock(FashionSelectedOutfitTryOnService.class);planner=mock(LlmToolRoutePlanner.class);
        var photo=images.saveIncoming("user","own black top photo",png,"image/png");
        refs.remember("user",new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,"v1",OpaqueUserKey.from("user"),"upload",photo.assetId(),photo.version(),photo.contentHash(),"top",List.of(new TemporaryGarmentImageAnalyzer.Garment("own-top","TOP","BLACK","STRIPED","自己的黑色条纹上衣","upper",new BigDecimal(".95")))));
        own=refs.active("user",images).getFirst();
        when(preparation.awaitReady(eq("user"),eq(own),any())).thenReturn(new TemporaryGarmentCutoutPreparationService.Preparation(TemporaryGarmentCutoutPreparationService.Status.READY,png,Instant.now(),Instant.now().plusSeconds(600),"ready"));
        var publicImage=images.saveIncoming(FashionReferenceImportService.PUBLIC_ASSET_OWNER,"quoted pants",png,"image/png");
        var c=mock(FashionExternalCandidate.class);when(c.candidateCode()).thenReturn("DATASET-test-1");when(c.displayName()).thenReturn("引用图中的裤子");when(c.categoryCode()).thenReturn("BOTTOM");when(c.subCategoryCode()).thenReturn("CASUAL_PANTS");when(c.colorPrimary()).thenReturn("OFF_WHITE");when(c.imageAssetId()).thenReturn(publicImage.assetId());when(c.imageAssetVersion()).thenReturn(1);when(c.imageSha256()).thenReturn(publicImage.contentHash());when(catalog.findByCandidateCode("DATASET-test-1")).thenReturn(Optional.of(c));
        pants=new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,c.candidateCode(),c.displayName(),"BOTTOM","CASUAL_PANTS","OFF_WHITE",FashionReferenceImportService.PUBLIC_ASSET_OWNER,c.imageAssetId(),1);
        var boards=new FashionSelectedOutfitService(images);ReflectionTestUtils.setField(boards,"temporaryReferences",refs);
        service=new StorefrontQuotedOutfitService(mock(JdbcTemplate.class),json,images,refs,catalog,outfits,boards,artifacts);
        ReflectionTestUtils.setField(service,"preparation",preparation);ReflectionTestUtils.setField(service,"tryOn",tryOn);ReflectionTestUtils.setField(service,"planner",planner);
        artifacts.begin("user");outfits.open("user","unrelated-current","CATALOG",List.of(new FashionSelectedOutfitStore.Option(1,List.of(pants,pants),"another pair","test",List.of())));
    }
    QuotedImageContext.Image quote(String prompt){return new QuotedImageContext.Image("RESULT_IMAGE","result",1,"hash","","old-tryon","","user","journey",prompt,List.of(pants),List.of(own));}
    List<StorefrontQuotedOutfitService.Item> pair(){return List.of(new StorefrontQuotedOutfitService.Item(StorefrontQuotedOutfitService.Origin.QUOTED,"quoted:0"),new StorefrontQuotedOutfitService.Item(StorefrontQuotedOutfitService.Origin.OWN_PHOTO,own.id()));}
    @Test void actualComposerUsesQuotedPantsAndOwnedTopWithoutCurrentRanksOrAnyPaidTryOn()throws Exception{
        try(var owner=RecommendationPreferenceContext.open("user","journey","new-request");var quote=QuotedImageContext.open(quote("这条裤子配自己的黑色上衣"))){
            assertThat(service.describe()).contains("quoted:0",own.id());assertThat(service.compose(pair())).contains("已搭好").doesNotContain("USER_CONFIRMED","有效属性来源");
            var selected=outfits.selected("user").orElseThrow();assertThat(selected.garments()).hasSize(2);
            assertThat(selected.garments().stream().filter(g->g.role().equals("BOTTOM")).findFirst()).contains(pants);
            var top=selected.garments().stream().filter(g->g.role().equals("TOP")).findFirst().orElseThrow();assertThat(top.origin().referenceId()).isEqualTo(own.id());assertThat(top.origin().sourceAssetId()).isEqualTo(own.assetId());
            assertThat(outfits.boardReadyForCurrentSelection("user")).isTrue();assertThat(QuotedImageContext.assembled()).isEqualTo(selected);
            assertThat(artifacts.artifactSnapshot()).singleElement().satisfies(a->assertThat(a.bytes().length).isGreaterThan(100));
            assertThat(artifacts.evidenceSnapshot()).contains(com.example.ykdsummer.ai.model.ToolExecutionEvidence.sourceVerified("compose_quoted_outfit","EXTERNAL_CANDIDATE",1),com.example.ykdsummer.ai.model.ToolExecutionEvidence.sourceVerified("compose_quoted_outfit","TEMPORARY_IMAGE",1));
            for(String source:List.of("EXTERNAL_CANDIDATE","CROSS_SOURCE")){
                var plan=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of("compose_quoted_outfit"),"","OUTFIT_BOARD","OUTFIT_BOARD",Set.of(),List.of(),source,"BOTTOM",LlmToolRoutePlanner.Constraints.empty(),List.of(),false,1);
                try(var session=AgentSessionContext.open(new AgentSessionContext.Snapshot("user","session","new-request","",plan))){
                    var guarded=new FashionResponseEvidenceGuard().evaluate("user","用这条裤子配自己的上衣","搭配图已附上",artifacts.artifactSnapshot(),artifacts.evidenceSnapshot());
                    assertThat(guarded.missingEvidence()).as(source).isEmpty();
                }
            }
        }
        verifyNoInteractions(tryOn,planner);assertThat(refs.active("user",images)).contains(own);assertThat(QuotedImageContext.assembled()).isNull();
    }
    @ParameterizedTest @ValueSource(strings={"FOREIGN_OWNER","FOREIGN_JOURNEY","WRONG_QUOTED_INDEX","FOREIGN_OWN_ID","OLD_CATALOG_VERSION","DUPLICATE_SLOT","EXPIRED_OWN_PHOTO","UNSHOWN_CATALOG","NO_REFERENCE"})
    void invalidIdentityNeverChangesThePreviousSelectionOrStartsCutout(String fault){
        var before=outfits.current("user").orElseThrow();var items=new ArrayList<>(pair());var q=quote("搭配这条裤子");
        if(fault.equals("WRONG_QUOTED_INDEX"))items.set(0,new StorefrontQuotedOutfitService.Item(StorefrontQuotedOutfitService.Origin.QUOTED,"quoted:2"));
        if(fault.equals("FOREIGN_OWN_ID"))items.set(1,new StorefrontQuotedOutfitService.Item(StorefrontQuotedOutfitService.Origin.OWN_PHOTO,"tg_other"));
        if(fault.equals("OLD_CATALOG_VERSION"))when(catalog.findByCandidateCode(pants.candidateCode()).orElseThrow().imageAssetVersion()).thenReturn(2);
        if(fault.equals("DUPLICATE_SLOT"))items.set(1,items.getFirst());
        if(fault.equals("EXPIRED_OWN_PHOTO"))images.deleteVersion("user",own.assetId(),own.version());
        if(fault.equals("UNSHOWN_CATALOG"))items.set(1,new StorefrontQuotedOutfitService.Item(StorefrontQuotedOutfitService.Origin.CATALOG,pants.candidateCode()));
        try(var owner=RecommendationPreferenceContext.open(fault.equals("FOREIGN_OWNER")?"other":"user",fault.equals("FOREIGN_JOURNEY")?"other":"journey","new");var quote=QuotedImageContext.open(fault.equals("NO_REFERENCE")?null:q)){
            assertThatThrownBy(()->service.compose(items)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(outfits.current("user")).contains(before);assertThat(artifacts.hasArtifacts()).isFalse();verifyNoInteractions(preparation,tryOn);
    }
    @Test void renderFailureKeepsPreviousSelectionAndCreatesNoFalseBoard(){
        var before=outfits.current("user").orElseThrow();images.deleteVersion(pants.assetOwner(),pants.assetId(),pants.assetVersion());
        try(var owner=RecommendationPreferenceContext.open("user","journey","new");var quote=QuotedImageContext.open(quote("搭配"))){assertThatThrownBy(()->service.compose(pair())).isInstanceOf(RuntimeException.class);}
        assertThat(outfits.current("user")).contains(before);assertThat(artifacts.hasArtifacts()).isFalse();verifyNoInteractions(tryOn);
    }
    @ParameterizedTest @ValueSource(strings={"OWNED_HISTORY","STALE_HISTORY"})
    void ownPhotoCanPairWithAnExactlyVersionedPreviouslySelectedCatalogItem(String scenario){
        var history=mock(StorefrontGarmentHistoryService.class);ReflectionTestUtils.setField(service,"history",history);
        var retained=mock(FashionExternalCandidate.class);when(retained.candidateCode()).thenReturn(pants.candidateCode());when(retained.imageAssetId()).thenReturn(pants.assetId());when(retained.imageAssetVersion()).thenReturn(scenario.equals("OWNED_HISTORY")?1:2);
        when(history.selected("journey","user")).thenReturn(List.of(retained));
        var q=new QuotedImageContext.Image("OWN_PHOTO",own.assetId(),own.version(),own.contentHash(),"","upload","","user","journey","我的这件上衣配之前那条裤子",List.of(),List.of(own));
        var items=List.of(new StorefrontQuotedOutfitService.Item(StorefrontQuotedOutfitService.Origin.OWN_PHOTO,own.id()),new StorefrontQuotedOutfitService.Item(StorefrontQuotedOutfitService.Origin.CATALOG,pants.candidateCode()));
        try(var owner=RecommendationPreferenceContext.open("user","journey","new");var quote=QuotedImageContext.open(q)){
            if(scenario.equals("OWNED_HISTORY")){assertThat(service.compose(items)).contains("已搭好");assertThat(outfits.selected("user").orElseThrow().garments()).contains(pants);}
            else {assertThatThrownBy(()->service.compose(items)).isInstanceOf(IllegalArgumentException.class);verifyNoInteractions(preparation,tryOn);}
        }
    }
    LlmToolRoutePlanner.Plan tryOnPlan(){return new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of("try_on_quoted_outfit"),"","TRY_ON","TRY_ON",Set.of(),List.of(),"TEMPORARY_IMAGE","BOTTOM",LlmToolRoutePlanner.Constraints.empty(),List.of(),true,1);}
    @Test void pendingNewTargetCannotFallBackToTryingTheUnchangedOldQuotedOutfit(){
        var task=new com.example.ykdsummer.fashion.domain.GarmentTaskContract("task",1,"user","journey","new",List.of(pants),new LlmToolRoutePlanner.Constraints("TOP",Set.of(),Set.of(),List.of(),List.of(new com.example.ykdsummer.fashion.domain.FashionGarmentRequirement("TOP","TOP","",List.of()))));
        try(var owner=RecommendationPreferenceContext.open("user","journey","new");var scope=com.example.ykdsummer.ai.orchestration.GarmentTaskContext.open();var q=QuotedImageContext.open(quote("找上衣并试穿"));var session=AgentSessionContext.open(new AgentSessionContext.Snapshot("user","","new","",tryOnPlan()))){
            com.example.ykdsummer.ai.orchestration.GarmentTaskContext.bind(task);assertThatThrownBy(()->service.tryOn(null)).hasMessageContaining("本轮新候选");verifyNoInteractions(tryOn,planner,preparation);
        }
    }
    @ParameterizedTest @ValueSource(strings={"DENIED","NO_EVIDENCE","WRONG_EVIDENCE","UNAVAILABLE"})
    void quotingOrAskingCanYouMatchDoesNotAuthorizePaidTryOn(String fault)throws Exception{
        var reply=fault.equals("UNAVAILABLE")?Optional.<com.fasterxml.jackson.databind.JsonNode>empty():Optional.of(json.readTree("{\"allowed\":"+!fault.equals("DENIED")+",\"evidence\":\""+(fault.equals("NO_EVIDENCE")?"":"试穿到我身上")+"\"}"));
        when(planner.proposeGuideJson(eq(JsonOutputContract.QUOTED_PAID_ACTION),anyString(),anyString())).thenReturn(reply);
        var before=outfits.current("user").orElseThrow();
        try(var owner=RecommendationPreferenceContext.open("user","journey","new");var quote=QuotedImageContext.open(quote("这条裤子搭配我的上衣，你能做到吗？"));var session=AgentSessionContext.open(new AgentSessionContext.Snapshot("user","session","new","",tryOnPlan()))){
            assertThatThrownBy(()->service.tryOn(pair())).isInstanceOf(IllegalArgumentException.class);
        }
        verifyNoInteractions(preparation,tryOn);assertThat(outfits.current("user")).contains(before);
    }
    @Test void explicitPaidRequestSubmitsTheNewFrozenPairOnlyAfterAuthorization()throws Exception{
        when(planner.proposeGuideJson(eq(JsonOutputContract.QUOTED_PAID_ACTION),anyString(),anyString())).thenReturn(Optional.of(json.readTree("{\"allowed\":true,\"evidence\":\"试穿到我身上\"}")));
        when(tryOn.submit("user")).thenAnswer(i->new FashionSelectedOutfitTryOnService.Submission(new ImageTaskStatusStore().start("user",ImageTaskStatusStore.Operation.REVISION,"test","board",1),outfits.selected("user").orElseThrow(),false));
        try(var owner=RecommendationPreferenceContext.open("user","journey","new");var quote=QuotedImageContext.open(quote("保留这条裤子，配自己的上衣并试穿到我身上"));var session=AgentSessionContext.open(new AgentSessionContext.Snapshot("user","session","new","",tryOnPlan()))){
            assertThat(service.tryOn(pair())).contains("已提交");assertThat(outfits.selected("user").orElseThrow().garments()).contains(pants);
        }
        var order=inOrder(planner,preparation,tryOn);order.verify(planner).proposeGuideJson(eq(JsonOutputContract.QUOTED_PAID_ACTION),anyString(),anyString());order.verify(preparation).awaitReady(eq("user"),eq(own),any());order.verify(tryOn).submit("user");
    }
}
