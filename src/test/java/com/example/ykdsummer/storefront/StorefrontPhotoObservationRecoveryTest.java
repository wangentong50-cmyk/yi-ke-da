package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorefrontPhotoObservationRecoveryTest {
    final ObjectMapper json=new ObjectMapper();
    final PhotoRecognitionWorkflow recognition=mock(PhotoRecognitionWorkflow.class);
    final StorefrontPhotoObservationService service=new StorefrontPhotoObservationService(mock(JdbcTemplate.class),json,
        mock(LocalImageAssetStore.class),mock(TemporaryGarmentImageAnalyzer.class),mock(TemporaryGarmentReferenceStore.class),
        mock(StorefrontTurnStore.class),mock(StorefrontPhotoConsentStore.class),new StorefrontProperties());
    final String hash="a".repeat(64);
    TemporaryGarmentImageAnalyzer.Garment garment(String id,String category){
        return new TemporaryGarmentImageAnalyzer.Garment(id,category,"BLACK","SOLID","衣服","",BigDecimal.ONE);
    }
    TemporaryGarmentImageAnalyzer.Result result(String asset,String sha,TemporaryGarmentImageAnalyzer.Garment... garments){
        return new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,
            TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,"scope","turn",asset,1,sha,"",List.of(garments));
    }
    StorefrontPhotoObservationService.Observation observation(TemporaryGarmentImageAnalyzer.Result base)throws Exception{
        service.setRecognition(recognition);
        return new StorefrontPhotoObservationService.Observation("observation","journey","user","request","timeline",1,
            base.assetId(),1,"NEEDS_CONFIRMATION",json.writeValueAsString(base),Instant.now().plusSeconds(600));
    }
    @Test void confirmedSameUploadWithAnotherAssetIdKeepsTheConfirmedPantsInsteadOfOldIdCollision()throws Exception{
        var base=result("observer",hash,garment("garment-2","TOP"));
        var pants=result("foreground",hash,garment("garment-2","BOTTOM"));
        when(recognition.current("journey","user")).thenReturn(List.of(new PhotoRecognitionWorkflow.View("r",2,"READY","",pants,"")));
        var merged=service.result(observation(base));
        assertThat(merged.assetId()).isEqualTo("observer");
        assertThat(merged.garments()).extracting(g->g.category()).containsExactly("TOP","BOTTOM");
        assertThat(merged.garments()).extracting(g->g.anchorId()).doesNotHaveDuplicates();
        verify(recognition).source("user",pants);
        verify(recognition).current("journey","user");
    }
    @Test void aDifferentPhotoCannotReplaceTheObservation()throws Exception{
        var base=result("observer",hash,garment("top","TOP"));
        var other=result("foreground","b".repeat(64),garment("pants","BOTTOM"));
        when(recognition.current("journey","user")).thenReturn(List.of(new PhotoRecognitionWorkflow.View("r",2,"READY","",other,"")));
        assertThat(service.result(observation(base))).isEqualTo(base);
        verify(recognition,never()).source(anyString(),any());
    }
    @ParameterizedTest @ValueSource(strings={"NEEDS_CONFIRMATION","NEEDS_RETAKE","SUPERSEDED","TEXT_ONLY"})
    void unreadyOrExpiredAliasCannotBeReused(String state)throws Exception{
        var base=result("observer",hash,garment("top","TOP"));var same=result("foreground",hash,garment("pants","BOTTOM"));
        when(recognition.current("journey","user")).thenReturn(List.of(new PhotoRecognitionWorkflow.View("r",2,state,"",same,"")));
        assertThat(service.result(observation(base))).isEqualTo(base);
        verify(recognition,never()).source(anyString(),any());
    }
    @Test void unavailableSourceIsNotTrustedEvenWhenTheStoredHashMatches()throws Exception{
        var base=result("observer",hash,garment("top","TOP"));var same=result("foreground",hash,garment("pants","BOTTOM"));
        when(recognition.current("journey","user")).thenReturn(List.of(new PhotoRecognitionWorkflow.View("r",2,"READY","",same,"")));
        when(recognition.source("user",same)).thenThrow(new IllegalArgumentException("source changed"));
        assertThatThrownBy(()->service.result(observation(base))).isInstanceOf(IllegalStateException.class);
    }
    @Test void exactSourceRescanMayAddAPreviouslyMissedGarment()throws Exception{
        var top=garment("top","TOP");var pants=garment("pants","BOTTOM");var base=result("observer",hash,top);
        when(recognition.latestResult("journey","user","observer",1)).thenReturn(result("observer",hash,pants));
        assertThat(service.result(observation(base)).garments()).containsExactly(top,pants);
        verify(recognition,never()).current(anyString(),anyString());
    }
    @Test void confirmingOnlyPantsNeverHidesTheAlreadyObservedTop()throws Exception{
        var top=garment("observer-top","TOP");var bottom=garment("observer-bottom","BOTTOM");var base=result("observer",hash,top,bottom);
        var confirmed=garment("foreground-bottom","BOTTOM");var alias=result("foreground",hash,confirmed);
        when(recognition.current("journey","user")).thenReturn(List.of(new PhotoRecognitionWorkflow.View("r",2,"READY","",alias,"")));
        var combined=service.result(observation(base));
        assertThat(combined.garments()).hasSize(2);assertThat(combined.garments().getFirst()).isEqualTo(top);
        assertThat(combined.garments().get(1).anchorId()).isEqualTo("observer-bottom");assertThat(combined.garments().get(1).category()).isEqualTo("BOTTOM");
    }
    @Test void twoSameRoleLayersCannotBeJoinedByCoincidentalLocalIds()throws Exception{
        var inner=garment("same-id","TOP");var outer=garment("outer","TOP");var base=result("observer",hash,inner,outer);
        var alias=result("foreground",hash,garment("same-id","TOP"));
        assertThat(StorefrontPhotoObservationService.mergeAlias(base,alias).garments()).containsExactly(inner,outer);
    }
    @Test void failedRescanCanRecoverTheFullOriginalInventoryWithoutDroppingTheConfirmedPart()throws Exception{
        var base=result("observer",hash);var pants=result("foreground",hash,garment("pants","BOTTOM"));
        var inventory=result("foreground",hash,garment("top","TOP"),garment("pants","BOTTOM"));
        when(recognition.current("journey","user")).thenReturn(List.of(new PhotoRecognitionWorkflow.View("r",2,"READY","",pants,"")));
        when(recognition.completeInventory("journey","user","r")).thenReturn(inventory);
        assertThat(service.result(observation(base))).isEqualTo(inventory);
    }
    @ParameterizedTest @ValueSource(strings={"VALID","WRONG_PHOTO"})
    void firstUseOfAnotherSlotReviewsOnlyItsExactOriginalAndKeepsTheOtherSlot(String mode)throws Exception{
        var jdbc=mock(JdbcTemplate.class);var analyzer=mock(TemporaryGarmentImageAnalyzer.class);
        var local=new StorefrontPhotoObservationService(jdbc,json,mock(LocalImageAssetStore.class),analyzer,mock(TemporaryGarmentReferenceStore.class),mock(StorefrontTurnStore.class),mock(StorefrontPhotoConsentStore.class),new StorefrontProperties());
        var top=garment("top","TOP");var pants=garment("pants","BOTTOM");var full=result("original",hash,top,pants);
        when(analyzer.verifyObservedGarment("user","new-request",full,"top")).thenReturn(result(mode.equals("VALID")?"original":"other",hash,garment("top","TOP")));
        try(var owner=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open("user","journey","new-request")){
            if(mode.equals("VALID"))assertThat(local.prepareGarment(observation(full),full,"top").garments()).containsExactly(top,pants);
            else {assertThatThrownBy(()->local.prepareGarment(observation(full),full,"top")).isInstanceOf(IllegalStateException.class);verifyNoInteractions(jdbc);}
        }
        verify(analyzer).verifyObservedGarment("user","new-request",full,"top");local.close();
    }
    @Test void readyAliasEvidenceFromDifferentAssetIsReviewedAgainstCurrentPhoto()throws Exception{
        var jdbc=mock(JdbcTemplate.class);var analyzer=mock(TemporaryGarmentImageAnalyzer.class);
        var local=new StorefrontPhotoObservationService(jdbc,json,mock(LocalImageAssetStore.class),analyzer,mock(TemporaryGarmentReferenceStore.class),mock(StorefrontTurnStore.class),mock(StorefrontPhotoConsentStore.class),new StorefrontProperties());
        var meta=json.createObjectNode().put("version","photo-color-review-v2").put("status","ACCEPTED_FINE").put("sourceAssetId","other-owned-asset").put("sourceVersion",1).put("sourceSha256",hash);
        var evidence=new PhotoGarmentEvidence("WHITE","TOP","REGULAR","T恤",BigDecimal.ONE,BigDecimal.ONE,List.of(),"MODEL_PROPOSED_REGION",null,"READY","verified","VISION_REVIEWED_ORIGINAL_PIXELS","WHITE",List.of(),List.of(),meta);
        var top=new TemporaryGarmentImageAnalyzer.Garment("top","TOP","WHITE","SOLID","白上衣","",BigDecimal.ONE,"REGULAR",BigDecimal.ONE,evidence);
        var full=result("original",hash,top);var reviewed=result("original",hash,garment("top","TOP"));
        when(analyzer.verifyObservedGarment("user","new-request",full,"top")).thenReturn(reviewed);
        try(var owner=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open("user","journey","new-request")){
            assertThat(local.prepareGarment(observation(full),full,"top").garments()).containsExactly(reviewed.garments().getFirst());
        }
        verify(analyzer).verifyObservedGarment("user","new-request",full,"top");local.close();
    }
}
