package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class StorefrontQuotedPhotoObservationTest {
    final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final LocalImageAssetStore images=mock(LocalImageAssetStore.class);
    final StorefrontPhotoConsentStore consent=mock(StorefrontPhotoConsentStore.class);
    final StorefrontProperties properties=new StorefrontProperties();
    final StorefrontPhotoObservationService service=spy(new StorefrontPhotoObservationService(jdbc,null,images,null,null,null,consent,properties));
    final byte[] pixels={1,2,3};final String sha=LocalImageAssetStore.sha256(pixels);
    final StorefrontPhotoObservationService.Observation observation=new StorefrontPhotoObservationService.Observation("observation","journey","owner","upload","timeline",1,"original",2,"READY","saved",Instant.now().plusSeconds(60));
    final TemporaryGarmentImageAnalyzer.Result result=mock(TemporaryGarmentImageAnalyzer.Result.class);
    void ready(){
        when(consent.isGranted("journey",properties.getPhotoProcessingConsentVersion())).thenReturn(true);
        doReturn(List.of(observation)).when(jdbc).query(anyString(),any(RowMapper.class),eq("journey"),eq("owner"),eq("upload"),eq("timeline"),eq(1),eq(StorefrontPhotoObservationService.VERSION));
        doReturn(result).when(service).result(observation);doReturn(List.of()).when(service).available(observation,result);
        when(result.userScope()).thenReturn(com.example.ykdsummer.common.security.OpaqueUserKey.from("owner"));when(result.contentHash()).thenReturn(sha);when(result.schemaVersion()).thenReturn(TemporaryGarmentImageAnalyzer.SCHEMA_VERSION);when(result.assetId()).thenReturn("original");when(result.version()).thenReturn(2);
        var original=mock(LocalImageAssetStore.StoredImage.class);when(images.find("owner","original",2)).thenReturn(Optional.of(original));when(images.readBytes(original)).thenReturn(pixels);
    }
    @Test void exactHistoricalUploadReusesItsOriginalAndRestoresOnlyVerifiedSlots(){
        ready();assertThat(service.quotedSource("journey","owner","upload","timeline",1,sha)).isPresent();verify(service).available(observation,result);
        verify(jdbc).query(contains("status IN ('READY','NEEDS_CONFIRMATION')"),any(RowMapper.class),eq("journey"),eq("owner"),eq("upload"),eq("timeline"),eq(1),eq(StorefrontPhotoObservationService.VERSION));
    }
    @Test void neverFallsBackToLatestPhotoWhenTheNamedVersionDoesNotMatch(){
        ready();assertThat(service.quotedSource("journey","owner","upload","timeline",2,sha)).isEmpty();verify(service,never()).available(any(),any());
    }
    @Test void foreignAnalysisCannotBecomeAnOwnedQuote(){
        ready();when(result.userScope()).thenReturn("another-owner");assertThat(service.quotedSource("journey","owner","upload","timeline",1,sha)).isEmpty();verify(service,never()).available(any(),any());
    }
    @Test void changedPixelsCannotRestoreVerifiedFacts(){
        ready();when(result.contentHash()).thenReturn("different");assertThat(service.quotedSource("journey","owner","upload","timeline",1,sha)).isEmpty();verify(service,never()).available(any(),any());
    }
    @Test void consentIsStillRequired(){
        assertThat(service.quotedSource("journey","owner","upload","timeline",1,sha)).isEmpty();verifyNoInteractions(jdbc,images);
    }
    @Test void cutoutWaitIsBoundedWithoutStartingANewTurnClock(){
        assertThat(StorefrontQuotedOutfitService.preparationWait()).isEqualTo(java.time.Duration.ofSeconds(90));
        var budget=new com.example.ykdsummer.ai.orchestration.AgentExecutionBudget(8,8).limitDeadline(Instant.now().plusSeconds(25));
        try(var ignored=com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder.open(budget)){
            assertThat(StorefrontQuotedOutfitService.preparationWait().toMillis()).isBetween(8_000L,10_000L);
            budget.limitDeadline(Instant.now().minusSeconds(1));assertThat(StorefrontQuotedOutfitService.preparationWait()).isZero();
        }
    }
}
