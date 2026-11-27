package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class StorefrontPhotoRecognitionControllerTest {
    StorefrontIdentityService identities;PhotoRecognitionWorkflow workflow;StorefrontTurnStore turns;MockMvc mvc;LocalImageAssetStore images;StorefrontMessageProcessor messages;
    @BeforeEach void setup(){identities=mock(StorefrontIdentityService.class);workflow=mock(PhotoRecognitionWorkflow.class);turns=mock(StorefrontTurnStore.class);
        var session=mock(StorefrontIdentityRepository.Session.class);var journey=mock(StorefrontIdentityRepository.Journey.class);when(session.journey()).thenReturn(journey);when(journey.active(any())).thenReturn(true);when(session.journeyId()).thenReturn("journey");when(session.scopedUserId()).thenReturn("owned-user");when(identities.current(nullable(String.class),nullable(String.class))).thenReturn(Optional.of(session));when(identities.validCsrf(nullable(String.class),eq("token"))).thenReturn(true);
        images=mock(LocalImageAssetStore.class);messages=mock(StorefrontMessageProcessor.class);var controller=new StorefrontPhotoRecognitionController(identities,workflow,images,turns);controller.setMessages(messages);mvc=MockMvcBuilders.standaloneSetup(controller).build();
    }
    @Test void noSessionAndNoCsrfCannotReadOrConfirmEvidence()throws Exception {
        when(identities.current(nullable(String.class),nullable(String.class))).thenReturn(Optional.empty());mvc.perform(get("/api/storefront/photo-recognition/current")).andExpect(status().isForbidden());
        mvc.perform(post("/api/storefront/photo-recognition/confirm").contentType("application/json").content("{\"id\":\"photo\",\"revision\":1}")).andExpect(status().isForbidden());verifyNoInteractions(workflow,turns);
    }
    @Test void activeSessionWithoutCsrfCannotMutate()throws Exception {mvc.perform(post("/api/storefront/photo-recognition/confirm").contentType("application/json").content("{\"id\":\"photo\",\"revision\":1}")).andExpect(status().isForbidden());verifyNoInteractions(workflow,turns);}
    @Test void confirmationUsesServerOwnerAndReturnsVersionConflict()throws Exception {
        when(workflow.decide(eq("journey"),eq("owned-user"),any())).thenThrow(new IllegalArgumentException("识别已更新"));
        mvc.perform(post("/api/storefront/photo-recognition/confirm").header(StorefrontController.CSRF_HEADER,"token").contentType("application/json").content("{\"id\":\"photo\",\"revision\":1,\"requestId\":\"req\",\"garmentId\":\"g\",\"mode\":\"CONFIRM\",\"color\":\"CYAN\"}")).andExpect(status().isConflict()).andExpect(jsonPath("code").value("PHOTO_CONFIRMATION_REQUIRED"));verify(workflow).decide(eq("journey"),eq("owned-user"),any());verifyNoInteractions(turns);
    }
    @Test void pendingRecognitionCannotQueueAContinuation()throws Exception {
        when(workflow.get("journey","owned-user","photo")).thenReturn(new PhotoRecognitionWorkflow.View("photo",2,"NEEDS_CONFIRMATION","",null,"找蓝色裤子"));
        mvc.perform(post("/api/storefront/photo-recognition/continue").header(StorefrontController.CSRF_HEADER,"token").contentType("application/json").content("{\"id\":\"photo\",\"revision\":\"2\"}")).andExpect(status().isConflict());verifyNoInteractions(turns);
    }
    @Test void authenticatedReadIsNotCacheableAndScoped()throws Exception {when(workflow.current("journey","owned-user")).thenReturn(List.of());mvc.perform(get("/api/storefront/photo-recognition/current")).andExpect(status().isOk()).andExpect(header().string("Cache-Control","no-store"));verify(workflow).current("journey","owned-user");}
    private PhotoRecognitionWorkflow.View direction(String id,String batch){var result=new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.NEEDS_DIRECTION,TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,"",batch,"asset",1,"a".repeat(64),PhotoMatchingIntent.QUESTION,List.of());return new PhotoRecognitionWorkflow.View(id,2,"NEEDS_DIRECTION","",result,"春天通勤，不要红色");}
    @Test void directionChoiceQueuesOwnedRevisionWithoutReuploadingImages()throws Exception {
        var v=direction("photo","batch");when(workflow.get("journey","owned-user","photo")).thenReturn(v);
        when(turns.enqueue(anyString(),anyString(),anyString(),anyString(),any(),any())).thenReturn(new StorefrontTurnStore.OperationSnapshot("request","QUEUED",null,null));
        mvc.perform(post("/api/storefront/photo-recognition/retry").header(StorefrontController.CSRF_HEADER,"token").header("X-Storefront-Request-ID","request").contentType("application/json").content("{\"id\":\"photo\",\"revision\":\"2\",\"sourceCategory\":\"BOTTOM\"}")).andExpect(status().isAccepted());
        var payload=org.mockito.ArgumentCaptor.forClass(Object.class);verify(turns).enqueue(eq("journey"),eq("request"),eq("MESSAGE"),anyString(),payload.capture(),any());
        var queued=(StorefrontMessageProcessor.MessagePayload)payload.getValue();org.assertj.core.api.Assertions.assertThat(queued.workflowAction()).isEqualTo("PHOTO_DIRECTION_CHOICE");org.assertj.core.api.Assertions.assertThat(queued.images()).isEmpty();org.assertj.core.api.Assertions.assertThat(queued.prompt()).contains("春天通勤，不要红色");org.assertj.core.api.Assertions.assertThat(PhotoMatchingIntent.resolve(queued.prompt()).categories()).containsExactly("BOTTOM");
        verifyNoInteractions(images,messages);verify(workflow,never()).image(anyString(),anyString(),anyString());
    }
    @Test void directionCannotBeConfirmedAsColorAndRequiresAnAllowedChoice()throws Exception {when(workflow.get("journey","owned-user","photo")).thenReturn(direction("photo","batch"));when(workflow.image(anyString(),anyString(),anyString())).thenReturn(mock(LocalImageAssetStore.StoredImage.class));mvc.perform(post("/api/storefront/photo-recognition/retry").header(StorefrontController.CSRF_HEADER,"token").contentType("application/json").content("{\"id\":\"photo\",\"revision\":\"2\",\"sourceCategory\":\"BAG\"}")).andExpect(status().isConflict());verifyNoInteractions(messages);}
}
