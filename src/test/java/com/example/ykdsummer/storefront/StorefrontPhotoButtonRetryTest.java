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

class StorefrontPhotoButtonRetryTest {
    byte[] png()throws Exception{var out=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(24,32,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",out);return out.toByteArray();}
    @ParameterizedTest @ValueSource(strings={"MODEL_REJECTED","NO_RESULTS","THREW","SUCCESS"})
    void aPhotoButtonMustKeepAnExactRetryUntilDeliverableCandidatesExist(String outcome)throws Exception {
        var json=new ObjectMapper().findAndRegisterModules();var jdbc=mock(JdbcTemplate.class);var own=mock(StorefrontOwnClothesService.class);var refs=mock(TemporaryGarmentReferenceStore.class);var images=mock(LocalImageAssetStore.class);
        var selections=mock(FashionExternalSelectionStore.class);var catalog=mock(FashionDatasetCandidateService.class);
        var guide=new StorefrontVisualGuideService(jdbc,json,mock(LlmToolRoutePlanner.class),mock(StorefrontTurnStore.class),catalog,selections,mock(FashionRecommendationPreferences.class),mock(VisualMemoryPolicyStore.class),mock(StoreWeatherPolicy.class),mock(StorefrontCandidateFeedbackService.class),mock(FashionSearchContextStore.class));
        ReflectionTestUtils.setField(guide,"temporaryReferences",refs);ReflectionTestUtils.setField(guide,"imageAssets",images);ReflectionTestUtils.setField(guide,"ownClothes",own);
        var reference=new TemporaryGarmentReferenceStore.Reference("own-top","photo",1,"top","hash","striped top","TOP","BLACK","STRIPED",new BigDecimal(".95"),Instant.now());
        when(refs.selected("user",images)).thenReturn(Optional.of(reference));
        String fingerprint=ReflectionTestUtils.invokeMethod(guide,"anchorFingerprint","user","BOTTOM");
        var q=json.readValue("{\"category\":\"BOTTOM\",\"excluded\":{\"COLOR\":[\"WHITE\"]},\"intent\":\"不要白色，想要深色系\"}",StorefrontVisualGuideService.Query.class);
        var proposal=new StorefrontVisualGuideService.Proposal("ANCHOR_PHOTO",json.writeValueAsString(Map.of("id",reference.id(),"context",fingerprint)),"搭照片里的上衣",q);
        var old=new StorefrontVisualGuideService.State("original-request",q,null,false,List.of(proposal),List.of(),Set.of(),List.of());var saved=new AtomicReference<>(old);
        when(jdbc.query(anyString(),any(RowMapper.class),eq("journey"),eq("user"))).thenAnswer(i->List.of(saved.get()));
        doAnswer(call->{saved.set(json.readValue((String)call.getArguments()[4],StorefrontVisualGuideService.State.class));return 1;}).when(jdbc).update(startsWith("INSERT INTO fashion_visual_guide_state"),any(),any(),any(),any());
        if(outcome.equals("THREW"))when(own.recommendConfirmedReference(eq("user"),eq(reference),anyString(),anyString(),anyString())).thenThrow(new IllegalStateException("provider unavailable"));
        else {
            ILinkReply reply=outcome.equals("SUCCESS")?new ILinkReply.Image(png(),"找到候选","gray pants",1):new ILinkReply.Text(outcome.equals("MODEL_REJECTED")?"选款条件未能通过核验":"没有符合条件的款式");
            when(own.recommendConfirmedReference(eq("user"),eq(reference),anyString(),anyString(),anyString())).thenReturn(new LocalChatWorkflowActionService.Result(true,"",reply,200));
        }
        try(var owner=RecommendationPreferenceContext.open("user","journey","button")) {
            var result=guide.button(new StorefrontTurnStore.Operation("journey","button","WORKFLOW","{}","user"),"VISUAL_APPROVE|original-request|0");
            if(outcome.equals("SUCCESS"))assertThat(result.reply().attachments()).hasSize(1);
            else {
                assertThat(result.reply().actions()).singleElement().satisfies(a->{assertThat(a.id()).isEqualTo("VISUAL_APPROVE|button|0");assertThat(a.label()).isEqualTo("按原条件重试");});
                assertThat(saved.get().query()).isEqualTo(q);assertThat(saved.get().proposals()).hasSize(1);
                var again=guide.button(new StorefrontTurnStore.Operation("journey","retry","WORKFLOW","{}","user"),"VISUAL_APPROVE|button|0");
                assertThat(again.reply().actions()).singleElement().satisfies(a->assertThat(a.id()).isEqualTo("VISUAL_APPROVE|retry|0"));
            }
        }
        boolean cleared=mockingDetails(jdbc).getInvocations().stream().anyMatch(i->i.getMethod().getName().equals("update")&&i.getArgument(0,String.class).startsWith("UPDATE fashion_visual_guide_state SET state_json=JSON_SET"));
        assertThat(cleared).isEqualTo(outcome.equals("SUCCESS"));
        verify(own).recommendConfirmedReference(eq("user"),eq(reference),eq("button"),eq(json.writeValueAsString(q)),eq("original-request"));
    }
    @ParameterizedTest @ValueSource(strings={"current-photo","current-observation","old-photo","old-observation"})
    void aCurrentPhotoAssetIdMustNotBeComparedToTheObservationRecordId(String requested)throws Exception {
        var json=new ObjectMapper().findAndRegisterModules();var observations=mock(StorefrontPhotoObservationService.class);
        var guide=new StorefrontVisualGuideService(mock(JdbcTemplate.class),json,mock(LlmToolRoutePlanner.class),mock(StorefrontTurnStore.class),mock(FashionDatasetCandidateService.class),mock(FashionExternalSelectionStore.class),mock(FashionRecommendationPreferences.class),mock(VisualMemoryPolicyStore.class),mock(StoreWeatherPolicy.class),mock(StorefrontCandidateFeedbackService.class),mock(FashionSearchContextStore.class));
        ReflectionTestUtils.setField(guide,"observations",observations);
        var o=new StorefrontPhotoObservationService.Observation("current-observation","journey","user","upload","current-photo",2,"",0,"QUEUED","",Instant.now().plusSeconds(600));
        when(observations.latest("journey","user")).thenReturn(Optional.of(o));
        var decision=json.readTree("{\"action\":\"PHOTO_CONTINUE\",\"searchScope\":\"COMPANION\",\"anchorIntent\":\"EXPLICIT\",\"anchorEvidence\":\"我自己的上衣\",\"anchorGarmentId\":\"top\",\"query\":{\"category\":\"BOTTOM\"},\"colors\":[]}");
        ((com.fasterxml.jackson.databind.node.ObjectNode)decision).put("anchorPhotoId",requested);
        var op=new StorefrontTurnStore.Operation("journey","request","MESSAGE","{}","user");
        try(var owner=RecommendationPreferenceContext.open("user","journey","request")) {
            Optional<StorefrontVisualGuideService.Result> result=ReflectionTestUtils.invokeMethod(guide,"observedPhotoMatch",op,null,decision,"搭配我自己的上衣");
            if(requested.startsWith("current")){
                assertThat(result.orElseThrow().reply().text()).doesNotContain("原照片已经更新");
                verify(observations).await(eq("journey"),eq("user"),eq("request"),eq(o),any(),eq("搭配我自己的上衣"),eq("top"));
            }else {assertThat(result.orElseThrow().reply().text()).contains("原照片已经更新");verify(observations,never()).await(anyString(),anyString(),anyString(),any(),any(),anyString(),anyString());}
        }
    }

}
