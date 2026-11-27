package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorefrontRetainedOutfitServiceTest {
    @TempDir Path root;
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    LocalImageAssetStore images;FashionSelectedOutfitStore outfits;
    FashionDatasetCandidateService catalog;StorefrontGarmentHistoryService history;
    ToolArtifactCollector artifacts;StorefrontRetainedOutfitService service;
    FashionSelectedOutfitService boards;FashionExternalSelectionStore external;
    FashionExternalCandidate top,pants;byte[] png;
    @BeforeEach void setup()throws Exception{
        var out=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(24,36,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",out);png=out.toByteArray();
        images=new LocalImageAssetStore(root);outfits=new FashionSelectedOutfitStore();catalog=mock(FashionDatasetCandidateService.class);
        history=mock(StorefrontGarmentHistoryService.class);artifacts=new ToolArtifactCollector();external=new FashionExternalSelectionStore();
        boards=spy(new FashionSelectedOutfitService(images));
        top=candidate("brown-top","TOP","SHIRT","BROWN");pants=candidate("white-pants","BOTTOM","CASUAL_PANTS","WHITE");
        when(history.selected("journey","user")).thenReturn(List.of(pants,top));
        service=new StorefrontRetainedOutfitService(history,catalog,images,outfits,boards,artifacts,mock(JdbcTemplate.class),json);
        ReflectionTestUtils.setField(service,"external",external);
        var unrelated=candidate("unrelated-blue-top","TOP","T_SHIRT","BLUE");
        outfits.open("user","old-current","CATALOG",List.of(new FashionSelectedOutfitStore.Option(3,List.of(FashionCrossSourceCompanionService.externalGarment(unrelated),FashionCrossSourceCompanionService.externalGarment(pants)),"unrelated current pair","test",List.of())));
        outfits.select("user",3);artifacts.begin("user");
    }
    FashionExternalCandidate candidate(String code,String category,String sub,String color){
        var image=images.saveIncoming(FashionReferenceImportService.PUBLIC_ASSET_OWNER,code,png,"image/png");
        var c=new FashionExternalCandidate("DATASET-"+code+"-1",code,category,sub,"UNISEX",color,List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.8,image.assetId(),image.version(),"image/png","",image.contentHash());
        when(catalog.findByCandidateCode(c.candidateCode())).thenReturn(Optional.of(c));return c;
    }
    StorefrontRetainedOutfitService.Item item(FashionExternalCandidate c){return new StorefrontRetainedOutfitService.Item(c.candidateCode(),c.imageAssetId(),c.imageAssetVersion());}
    List<StorefrontRetainedOutfitService.Item> pair(){return List.of(item(top),item(pants));}
    @Test void combinesEarlierBrownShirtAndLaterWhitePantsByExactIdsDespiteUnrelatedCurrentRanks(){
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var retained=RetainedGarmentContext.open("user","journey","request",List.of(pants,top))){
            assertThat(service.context()).contains(top.candidateCode(),pants.candidateCode(),"imageAssetVersion");
            assertThat(service.compose(pair())).contains("已搭好");
            var selected=outfits.selected("user").orElseThrow();
            assertThat(selected.garments().stream().map(FashionSelectedOutfitStore.Garment::candidateCode)).containsExactly(top.candidateCode(),pants.candidateCode());
            assertThat(outfits.boardReadyForCurrentSelection("user")).isTrue();
            assertThat(RetainedGarmentContext.current().assembled()).isEqualTo(selected);
            assertThat(artifacts.artifactSnapshot()).hasSize(1);
            assertThat(artifacts.evidenceSnapshot()).contains(ToolExecutionEvidence.sourceVerified("compose_retained_outfit","EXTERNAL_CANDIDATE",2));
            var plan=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of("compose_retained_outfit"),"","OUTFIT_BOARD","OUTFIT_BOARD",Set.of(),List.of(),"EXTERNAL_CANDIDATE","OUTFIT",LlmToolRoutePlanner.Constraints.empty(),List.of(),false,1);
            try(var session=AgentSessionContext.open(new AgentSessionContext.Snapshot("user","session","request","",plan));var turn=AgentGuideTurnOutcome.open()){
                assertThat(new FashionResponseEvidenceGuard().evaluate("user","白裤子配刚才棕色上衣","已搭好，图片如下。",artifacts.artifactSnapshot(),artifacts.evidenceSnapshot()).missingEvidence()).isEmpty();
                AgentGuideTurnOutcome.complete(plan,artifacts.evidenceSnapshot());assertThat(turn.plannedBoard()).isTrue();assertThat(turn.tryOnSubmitted()).isFalse();
            }
            service.compose(pair());verify(boards,times(1)).compose(eq("user"),any());assertThat(artifacts.artifactSnapshot()).hasSize(1);
        }
        assertThat(RetainedGarmentContext.current()).isNull();
    }
    @ParameterizedTest @ValueSource(strings={"FOREIGN_OWNER","FOREIGN_JOURNEY","FOREIGN_REQUEST","UNSELECTED","STALE_VERSION","STALE_ASSET","HISTORY_REMOVED","DUPLICATE_ROLE","INCOMPLETE","QUOTED"})
    void invalidSourcesDoNotChangeSelectionOrRender(String fault){
        var before=outfits.current("user").orElseThrow();var items=new ArrayList<>(pair());
        if(fault.equals("UNSELECTED"))items.set(0,item(candidate("unknown","TOP","SHIRT","BLUE")));
        if(fault.equals("STALE_VERSION"))items.set(0,new StorefrontRetainedOutfitService.Item(top.candidateCode(),top.imageAssetId(),2));
        if(fault.equals("STALE_ASSET"))items.set(0,new StorefrontRetainedOutfitService.Item(top.candidateCode(),"other",1));
        if(fault.equals("HISTORY_REMOVED"))when(history.selected("journey","user")).thenReturn(List.of(pants));
        if(fault.equals("DUPLICATE_ROLE"))items.set(0,item(pants));
        if(fault.equals("INCOMPLETE"))items.removeFirst();
        try(var owner=RecommendationPreferenceContext.open(fault.equals("FOREIGN_OWNER")?"other":"user",fault.equals("FOREIGN_JOURNEY")?"other":"journey",fault.equals("FOREIGN_REQUEST")?"other":"request");
            var retained=RetainedGarmentContext.open("user","journey","request",List.of(pants,top));
            var quote=QuotedImageContext.open(fault.equals("QUOTED")?new QuotedImageContext.Image("RESULT_IMAGE","image",1,"sha","","source",""):null)){
            assertThatThrownBy(()->service.compose(items)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(outfits.current("user")).contains(before);verifyNoInteractions(boards);assertThat(artifacts.hasArtifacts()).isFalse();
    }
    @Test void missingOriginalImageKeepsPreviousStateAndNeverSubstitutesAnotherGarment(){
        var before=outfits.current("user").orElseThrow();images.deleteVersion(FashionReferenceImportService.PUBLIC_ASSET_OWNER,top.imageAssetId(),top.imageAssetVersion());
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var retained=RetainedGarmentContext.open("user","journey","request",List.of(pants,top))){assertThatThrownBy(()->service.compose(pair())).isInstanceOf(IllegalArgumentException.class);}
        assertThat(outfits.current("user")).contains(before);assertThat(artifacts.hasArtifacts()).isFalse();verifyNoInteractions(boards);
    }
    @Test void renderFailureDoesNotPublishASelectionOrFalseImage(){
        var before=outfits.current("user").orElseThrow();doThrow(new IllegalStateException("render unavailable")).when(boards).compose(eq("user"),any());
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var retained=RetainedGarmentContext.open("user","journey","request",List.of(pants,top))){assertThatThrownBy(()->service.compose(pair())).hasMessage("render unavailable");}
        assertThat(outfits.current("user")).contains(before);assertThat(artifacts.hasArtifacts()).isFalse();
    }
}
