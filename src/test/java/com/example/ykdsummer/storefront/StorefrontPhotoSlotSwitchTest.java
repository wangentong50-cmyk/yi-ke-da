package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.localchat.LocalChatWorkflowActionService;
import com.example.ykdsummer.weather.StoreWeatherPolicy;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.*;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StorefrontPhotoSlotSwitchTest {
    TemporaryGarmentImageAnalyzer.Garment garment(String id,String category){
        var e=new PhotoGarmentEvidence("BLACK",category,"REGULAR","",BigDecimal.ONE,BigDecimal.ONE,List.of(),"REGION",null,"READY","verified","USER_CONFIRMED");
        return new TemporaryGarmentImageAnalyzer.Garment(id,category,"BLACK","STRIPED","original "+category,"",BigDecimal.ONE,"REGULAR",BigDecimal.ONE,e);
    }
    @ParameterizedTest @ValueSource(strings={"WRONG_SLOT","STALE_LOCAL_ID","CORRECT_ID","FAILED_WITH_GOOD_RESULT","TWO_TOPS","PREPARATION_UNAVAILABLE","NEXT_BATCH"})
    void switchingFromOwnPantsToOwnTopKeepsTargetAndRepairsOnlyUniqueOwnedSlot(String mode)throws Exception{
        var json=new ObjectMapper().findAndRegisterModules();var jdbc=mock(JdbcTemplate.class);var observations=mock(StorefrontPhotoObservationService.class);
        var own=mock(StorefrontOwnClothesService.class);var refs=mock(TemporaryGarmentReferenceStore.class);var images=mock(LocalImageAssetStore.class);
        var guide=new StorefrontVisualGuideService(jdbc,json,mock(LlmToolRoutePlanner.class),mock(StorefrontTurnStore.class),mock(FashionDatasetCandidateService.class),new FashionExternalSelectionStore(),mock(FashionRecommendationPreferences.class),mock(VisualMemoryPolicyStore.class),mock(StoreWeatherPolicy.class),mock(StorefrontCandidateFeedbackService.class),mock(FashionSearchContextStore.class));
        ReflectionTestUtils.setField(guide,"observations",observations);ReflectionTestUtils.setField(guide,"ownClothes",own);ReflectionTestUtils.setField(guide,"temporaryReferences",refs);ReflectionTestUtils.setField(guide,"imageAssets",images);
        var top=garment("original-top","TOP");var bottom=garment("original-pants","BOTTOM");
        var garments=new ArrayList<>(List.of(top,bottom));if(mode.equals("TWO_TOPS"))garments.add(garment("other-top","TOP"));
        var inventory=new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,"scope","turn","photo",1,"a".repeat(64),"original",garments);
        var observation=new StorefrontPhotoObservationService.Observation("obs","journey","user","upload","timeline",1,"photo",1,mode.equals("FAILED_WITH_GOOD_RESULT")?"FAILED":"READY",json.writeValueAsString(inventory),Instant.now().plusSeconds(900));
        when(observations.latest("journey","user")).thenReturn(Optional.of(observation));when(observations.result(observation)).thenReturn(inventory);
        when(observations.prepareGarment(eq(observation),eq(inventory),anyString())).thenReturn(inventory);
        var reference=new TemporaryGarmentReferenceStore.Reference("own-top","photo",1,top.anchorId(),inventory.contentHash(),"striped top","TOP","BLACK","STRIPED",BigDecimal.ONE,Instant.now());
        when(observations.available(observation,inventory)).thenReturn(List.of(reference));when(refs.selected("user",images)).thenReturn(Optional.of(reference));
        var q=json.readValue("{\"category\":\"BOTTOM\",\"preferred\":{\"COLOR_TONE\":\"LIGHT\"},\"intent\":\"保留自己的上衣，找浅色裤子，优先蓝色或者白色，其他也可接受\"}",StorefrontVisualGuideService.Query.class);
        var old=new StorefrontVisualGuideService.State("old",q,null,true,List.of(),List.of(),mode.equals("NEXT_BATCH")?Set.of("PHOTO_SEARCH_ACTION:MORE_OPTIONS"):Set.of(),List.of());var saved=new AtomicReference<>(old);
        when(jdbc.query(anyString(),any(RowMapper.class),eq("journey"),eq("user"))).thenAnswer(a->List.of(saved.get()));
        doAnswer(a->{saved.set(json.readValue((String)a.getArgument(4),StorefrontVisualGuideService.State.class));return 1;}).when(jdbc).update(startsWith("INSERT INTO fashion_visual_guide_state"),any(),any(),any(),any());
        var bytes=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(20,30,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",bytes);
        when(own.recommendConfirmedReference(eq("user"),eq(reference),anyString(),anyString(),anyString())).thenReturn(new LocalChatWorkflowActionService.Result(true,"",new ILinkReply.Image(bytes.toByteArray(),"found","pants",1),200));
        when(own.recommendConfirmedReference(eq("user"),eq(reference),anyString(),anyString(),anyString(),eq("MORE_OPTIONS"))).thenReturn(new LocalChatWorkflowActionService.Result(true,"",new ILinkReply.Image(bytes.toByteArray(),"found","pants",1),200));
        if(mode.equals("PREPARATION_UNAVAILABLE"))when(own.recommendConfirmedReference(eq("user"),eq(reference),anyString(),anyString(),anyString())).thenReturn(new LocalChatWorkflowActionService.Result(true,"",new ILinkReply.Text("原衣物单品图尚未通过外观核对，请稍后按原要求重试。"),200));
        String selected=mode.equals("CORRECT_ID")?top.anchorId():mode.equals("STALE_LOCAL_ID")?"old-analysis-id":bottom.anchorId();
        try(var scope=RecommendationPreferenceContext.open("user","journey","request")){
            StorefrontVisualGuideService.Result result=ReflectionTestUtils.invokeMethod(guide,"useObservation",new StorefrontTurnStore.Operation("journey","request","MESSAGE","{}","user"),old,"obs",q,q.intent(),selected);
            if(mode.equals("TWO_TOPS")){assertThat(result.reply().actions()).hasSize(2);verifyNoInteractions(own);}
            else {if(mode.equals("PREPARATION_UNAVAILABLE")){assertThat(result.reply().attachments()).isEmpty();assertThat(result.reply().text()).contains("外观核对");assertThat(result.reply().actions()).singleElement().satisfies(a->assertThat(a.id()).isEqualTo("PHOTO_MATCH_CONTINUE|obs|original-top"));}else assertThat(result.reply().attachments()).hasSize(1);assertThat(saved.get().query()).isEqualTo(q);if(mode.equals("NEXT_BATCH")){verify(own).recommendConfirmedReference(eq("user"),eq(reference),eq("request"),eq(json.writeValueAsString(q)),eq("old"),eq("MORE_OPTIONS"));assertThat(saved.get().asked()).contains("PHOTO_SEARCH_ACTION:MORE_OPTIONS");}else verify(own).recommendConfirmedReference(eq("user"),eq(reference),eq("request"),eq(json.writeValueAsString(q)),eq("old"));}
        }
    }
}
