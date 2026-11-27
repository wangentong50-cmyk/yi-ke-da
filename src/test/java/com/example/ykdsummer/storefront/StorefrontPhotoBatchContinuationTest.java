package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.ai.orchestration.ConfirmedPhotoMatchContext;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.common.security.OpaqueUserKey;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.localchat.*;
import com.example.ykdsummer.weather.StoreWeatherPolicy;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.*;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StorefrontPhotoBatchContinuationTest {
    @TempDir Path root;
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    final String query="{\"category\":\"PANTS\",\"excluded\":{\"COLOR_TONE\":[\"DARK\"]},\"intent\":\"浅色裤子，不要深色\"}";
    ColorConstraint light(){return new ColorConstraint("BOTTOM","LIGHT",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.TONE,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"浅色的裤子",ColorConstraint.Requirement.PREFERRED,true);}
    TemporaryGarmentReferenceStore.ExternalCandidate candidate(String id){return new TemporaryGarmentReferenceStore.ExternalCandidate(id,id,"BOTTOM","PANTS","GRAY","REGULAR","SOLID",List.of(),"image-"+id,1,"EXACT","ACCEPTED");}

    @ParameterizedTest @ValueSource(strings={"BEFORE_SELECT","AFTER_SELECT","BOARD_READY","TRYON_RUNNING","TRYON_COMPLETED","EMPTY","PROVIDER_FAILURE"})
    void refreshPreservesTheOwnedAnchorFullQueryOldPagesAndSeenHistory(String phase)throws Exception {
        var images=new LocalImageAssetStore(root);var refs=new TemporaryGarmentReferenceStore();var ingress=mock(LocalChatIngressService.class);
        var sheets=mock(StorefrontSearchSheetStore.class);var own=new StorefrontOwnClothesService(refs,images,ingress);own.setSearchSheets(sheets);
        var photo=images.saveIncoming("user","public fixture",new byte[]{1,2,3},"image/png");
        refs.remember("user",new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,"v1",OpaqueUserKey.from("user"),"upload",photo.assetId(),photo.version(),photo.contentHash(),"own top",
            List.of(new TemporaryGarmentImageAnalyzer.Garment("top","TOP","BLACK","STRIPED","own black top","upper",new BigDecimal(".95")))));
        var anchor=refs.active("user",images).getFirst();
        refs.rememberGuideChoice("user",List.of(anchor.id()));refs.selectPendingById("user",anchor.id(),images,refs.currentSessionId("user").orElseThrow());
        refs.rememberExternalCandidates("user",anchor.id(),"COMPANION","BOTTOM","light pants","",List.of(candidate("old")));
        var original=refs.currentExternalBatch("user",images).orElseThrow();
        if(!phase.equals("BEFORE_SELECT"))refs.selectExternalCandidate("user",1,images,original.sessionId());
        if(Set.of("BOARD_READY","TRYON_RUNNING","TRYON_COMPLETED").contains(phase))refs.markBoardComposed("user",anchor,original.sessionId(),"old",1);
        var selected=refs.selectedOutfitIdentity("user",images);boolean board=refs.boardReadyForCurrentSelection("user",images);
        try(var owner=RecommendationPreferenceContext.open("user","journey","refresh");var policy=EffectiveColorContext.open(new EffectiveColorPolicy(List.of(light())))) {
            var ref=new LlmToolRoutePlanner.Reference("TEMPORARY_GARMENT",anchor.id(),anchor.assetId(),anchor.version());
            var source=ConfirmedPhotoSearchPlan.capture("user","previous-request",query,ref,"BOTTOM");when(sheets.previousEvidence()).thenReturn(source);
            when(ingress.submit(eq("user"),anyString(),eq(List.of()),eq("refresh"))).thenAnswer(call->{
                assertThat(refs.currentExternalBatch("user",images)).contains(original);
                assertThat(refs.selectedOutfitIdentity("user",images)).isEqualTo(selected);
                assertThat(refs.boardReadyForCurrentSelection("user",images)).isEqualTo(board);
                assertThat(refs.seenCandidateCodes("user",anchor.id())).containsExactly("old");
                var plan=ConfirmedPhotoMatchContext.executablePlan();assertThat(plan.references()).containsExactly(ref);
                assertThat(plan.targetSlot()).isEqualTo("BOTTOM");assertThat(plan.constraints().category()).isEqualTo("PANTS");
                assertThat(plan.constraints().colors()).containsExactly(light());
                assertThat(plan.constraints().garments().getFirst().predicates()).isEmpty(); // Never invent FULL_LENGTH.
                assertThat(call.getArgument(1,String.class)).contains(query);
                if(phase.equals("PROVIDER_FAILURE"))throw new IllegalStateException("offline");
                if(!phase.equals("EMPTY"))refs.rememberExternalCandidates("user",anchor.id(),"COMPANION","BOTTOM","light pants","",List.of(candidate("new")));
                return new ILinkReply.Text("result");
            });
            if(phase.equals("PROVIDER_FAILURE"))assertThatThrownBy(()->own.continueConfirmedCandidates("user","refresh",query)).isInstanceOf(IllegalStateException.class);
            else assertThat(own.continueConfirmedCandidates("user","refresh",query).accepted()).isTrue();
        }
        assertThat(ConfirmedPhotoMatchContext.current()).isNull();
        if(Set.of("EMPTY","PROVIDER_FAILURE").contains(phase)){
            assertThat(refs.currentExternalBatch("user",images)).contains(original);assertThat(refs.selectedOutfitIdentity("user",images)).isEqualTo(selected);
        }else{
            assertThat(refs.seenCandidateCodes("user",anchor.id())).containsExactlyInAnyOrder("old","new");
            assertThat(refs.restorePreviousBatch("user",images)).contains(original);
            assertThat(refs.restoreNextBatch("user",images).orElseThrow().candidates()).containsExactly(candidate("new"));
        }
    }

    @ParameterizedTest @ValueSource(strings={"FOREIGN_USER","FOREIGN_JOURNEY","WRONG_VERSION","WRONG_ANCHOR","DRAFT","EXPIRED","NO_SOURCE","SIMILAR","TARGET_CHANGED","DELETED_PHOTO"})
    void staleOrUnownedBatchCannotFallBackToFreePlanning(String fault)throws Exception {
        var images=new LocalImageAssetStore(root);var refs=new TemporaryGarmentReferenceStore();var ingress=mock(LocalChatIngressService.class);var sheets=mock(StorefrontSearchSheetStore.class);
        var own=new StorefrontOwnClothesService(refs,images,ingress);own.setSearchSheets(sheets);
        var photo=images.saveIncoming("user","fixture",new byte[]{1,2,3},"image/png");
        refs.remember("user",new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,"v1",OpaqueUserKey.from("user"),"upload",photo.assetId(),1,photo.contentHash(),"top",List.of(new TemporaryGarmentImageAnalyzer.Garment("top","TOP","BLACK","SOLID","top","upper",new BigDecimal(".95")))));
        var anchor=refs.active("user",images).getFirst();refs.rememberExternalCandidates("user",anchor.id(),fault.equals("SIMILAR")?"SIMILAR":"COMPANION","BOTTOM","","",List.of(candidate("old")));
        try(var owner=RecommendationPreferenceContext.open("user","journey","refresh")){
            var ref=new LlmToolRoutePlanner.Reference("TEMPORARY_GARMENT",fault.equals("WRONG_ANCHOR")?"other":anchor.id(),anchor.assetId(),fault.equals("WRONG_VERSION")?2:1);
            var source=ConfirmedPhotoSearchPlan.capture("user","previous",query,ref,"BOTTOM");
            source=new SearchEvidenceContext.Source(fault.equals("FOREIGN_USER")?"other":"user",fault.equals("FOREIGN_JOURNEY")?"other":"journey",source.request(),source.evidenceText(),source.plan(),System.currentTimeMillis()-(fault.equals("EXPIRED")?7_200_001:0),!fault.equals("DRAFT"));
            when(sheets.previousEvidence()).thenReturn(fault.equals("NO_SOURCE")?null:source);
            if(fault.equals("DELETED_PHOTO"))images.deleteVersion("user",photo.assetId(),1);
            if(fault.equals("TARGET_CHANGED"))assertThatThrownBy(()->own.continueConfirmedCandidates("user","refresh","{\"category\":\"TOP\"}")).isInstanceOf(IllegalArgumentException.class);
            else assertThat(own.continueConfirmedCandidates("user","refresh",query).accepted()).isFalse();
        }
        verifyNoInteractions(ingress);
    }

    @ParameterizedTest @ValueSource(strings={"MORE_OPTIONS","FIND_MORE_OPTIONS","EMPTY","PROVIDER_FAILURE","STALE","PENDING"})
    void actualGuideContinuationConsumesTemporaryButtonsAndRetainsRetry(String outcome)throws Exception {
        var jdbc=mock(JdbcTemplate.class);var turns=mock(StorefrontTurnStore.class);var own=mock(StorefrontOwnClothesService.class);var router=mock(LlmToolRoutePlanner.class);
        var guide=new StorefrontVisualGuideService(jdbc,json,router,turns,mock(FashionDatasetCandidateService.class),mock(FashionExternalSelectionStore.class),mock(FashionRecommendationPreferences.class),mock(VisualMemoryPolicyStore.class),mock(StoreWeatherPolicy.class),mock(StorefrontCandidateFeedbackService.class),mock(FashionSearchContextStore.class));guide.setOwnClothes(own);
        var q=json.readValue(query,StorefrontVisualGuideService.Query.class);var state=new StorefrontVisualGuideService.State("previous",q,null,true,outcome.equals("PENDING")?List.of(new StorefrontVisualGuideService.Proposal("ANCHOR_PHOTO","{}","搭照片里的上衣",q)):List.of(),List.of(),Set.of("ANCHOR_LANE:PHOTO"),List.of());
        when(jdbc.query(anyString(),any(RowMapper.class),eq("journey"),eq("user"))).thenReturn(List.of(state));
        when(turns.timeline("journey")).thenReturn(List.of(json.readTree("{\"attachments\":[{\"selectionAction\":{\"type\":\"TEMPORARY_EXTERNAL_CANDIDATE\"}}]}")));
        if(outcome.equals("PROVIDER_FAILURE"))when(own.continueConfirmedCandidates(anyString(),anyString(),anyString())).thenThrow(new IllegalStateException("offline"));
        else {
            var bytes=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(20,30,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",bytes);
            ILinkReply reply=outcome.endsWith("OPTIONS")?new ILinkReply.Image(bytes.toByteArray(),"new pants","gray pants",1):new ILinkReply.Text("no new candidates");
            when(own.continueConfirmedCandidates(anyString(),anyString(),anyString())).thenReturn(new LocalChatWorkflowActionService.Result(!outcome.equals("STALE"),"conditions changed",reply,outcome.equals("STALE")?409:200));
        }
        try(var owner=RecommendationPreferenceContext.open("user","journey","refresh")){
            var result=guide.continuationButton(new StorefrontTurnStore.Operation("journey","refresh","WORKFLOW","{}","user"),outcome.equals("FIND_MORE_OPTIONS")?outcome:"MORE_OPTIONS").orElseThrow();
            if(outcome.equals("PENDING")){assertThat(result.reply().actions()).extracting(LocalChatCandidateActionService.QuickAction::id).contains("VISUAL_APPROVE|previous|0");verifyNoInteractions(own);return;}
            if(outcome.equals("STALE"))assertThat(result.reply().actions()).isEmpty();
            else assertThat(result.reply().actions()).extracting(LocalChatCandidateActionService.QuickAction::id).contains("MORE_OPTIONS");
            if(outcome.endsWith("OPTIONS"))assertThat(result.reply().attachments()).hasSize(1);
        }
        verify(own).continueConfirmedCandidates("user","refresh",json.writeValueAsString(q));verifyNoInteractions(router);
        verify(jdbc,never()).update(anyString(),any(Object[].class));
    }
}
