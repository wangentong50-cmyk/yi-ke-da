package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.localchat.LocalChatController;
import com.example.ykdsummer.localchat.LocalChatIngressService;
import com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class StorefrontMessageProcessorTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"PHOTO_DIRECTION_CHOICE","PHOTO_RECOGNITION_CONTINUE"})
    void readyPhotoContinuationUsesOwnedGarmentHandoffInsteadOfUnboundMainPrompt(String entry)throws Exception {
        var json=new ObjectMapper();var turns=mock(StorefrontTurnStore.class);var ingress=mock(LocalChatIngressService.class);
        var processor=new StorefrontMessageProcessor(ingress,mock(LocalImageAssetStore.class),turns,json);
        var workflow=mock(com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.class);processor.setPhotoRecognition(workflow);
        var analyzer=mock(com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.class);processor.setPhotoAnalyzer(analyzer);
        var own=mock(StorefrontOwnClothesService.class);processor.setOwnClothes(own);
        var garment=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Garment("g","TOP","BLUE","SOLID","original","",java.math.BigDecimal.ONE);
        var result=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Result(com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,"v1","scope","batch","asset",1,"a".repeat(64),"",List.of(garment));
        String prompt="保留照片中的这件上衣，推荐下装来搭配";
        var ready=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.View("photo",3,"READY","",result,prompt);
        var direction=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.View("photo",2,"NEEDS_DIRECTION","",result,"");
        when(workflow.get("journey","user","photo")).thenReturn(entry.equals("PHOTO_DIRECTION_CHOICE")?direction:ready);
        when(workflow.current("journey","user")).thenReturn(entry.equals("PHOTO_DIRECTION_CHOICE")?List.of(direction):List.of(ready));
        when(analyzer.resolveDirection(eq("user"),eq("request"),anyString(),eq(result))).thenReturn(result);
        when(workflow.finishDirection(eq("journey"),eq("user"),eq("photo"),eq(3),anyString(),eq(result))).thenReturn(ready);
        when(own.resumeConfirmedRecognition(eq("user"),eq(ready),eq("request"),anyString())).thenReturn(Optional.of(new com.example.ykdsummer.localchat.LocalChatWorkflowActionService.Result(true,"",new com.example.ykdsummer.bot.service.ILinkReply.Text("owned candidates"),200)));
        var payload=new StorefrontMessageProcessor.MessagePayload(prompt,"",List.of(),entry,"photo:"+(entry.equals("PHOTO_DIRECTION_CHOICE")?2:3),"");
        var op=new StorefrontTurnStore.Operation("journey","request","MESSAGE",json.writeValueAsString(payload),"user");
        processor.execute(op,"worker");
        verify(own).resumeConfirmedRecognition(eq("user"),eq(ready),eq("request"),anyString());verifyNoInteractions(ingress);
        verify(turns).completeOperation(eq(op),eq("worker"),eq(200),any(),any(),any());
    }

    @Test void uploadedDirectionReplyIsNotOverwrittenAsAColorDispute()throws Exception{
        var json=new ObjectMapper();var turns=mock(StorefrontTurnStore.class);var ingress=mock(LocalChatIngressService.class);var assets=mock(LocalImageAssetStore.class);var processor=new StorefrontMessageProcessor(ingress,assets,turns,json);var workflow=mock(com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.class);processor.setPhotoRecognition(workflow);
        var image=mock(LocalImageAssetStore.StoredImage.class);when(assets.find("storefront-timeline:journey","asset",1)).thenReturn(Optional.of(image));when(assets.readBytes(image)).thenReturn(new byte[]{1});
        var raw=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Result(com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status.NEEDS_DIRECTION,com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,"","turn","asset",1,"a".repeat(64),"",List.of());when(workflow.pending("journey","user")).thenReturn(true);when(workflow.current("journey","user")).thenReturn(List.of(new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.View("photo",1,"NEEDS_DIRECTION","",raw,"")));when(ingress.submit(eq("user"),anyString(),anyList(),eq("request"))).thenReturn(new com.example.ykdsummer.bot.service.ILinkReply.Text("临时模型描述"));
        var payload=new StorefrontMessageProcessor.MessagePayload("","MY_CLOTHES",List.of(new StorefrontMessageProcessor.ImageRef("asset",1,"image/png")));var op=new StorefrontTurnStore.Operation("journey","request","MESSAGE",json.writeValueAsString(payload),"user");processor.execute(op,"worker");
        var reply=org.mockito.ArgumentCaptor.forClass(Object.class);verify(turns).completeOperation(eq(op),eq("worker"),eq(200),reply.capture(),any(),any());org.assertj.core.api.Assertions.assertThat(((LocalChatController.MessageView)reply.getValue()).text()).isEqualTo(com.example.ykdsummer.ai.service.PhotoMatchingIntent.QUESTION);
    }

    @Test void invalidResponseIsAnHonestRetryQuestionRatherThanAColorDispute()throws Exception {
        var json=new ObjectMapper();var turns=mock(StorefrontTurnStore.class);var ingress=mock(LocalChatIngressService.class);var processor=new StorefrontMessageProcessor(ingress,mock(LocalImageAssetStore.class),turns,json);var recognition=mock(com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.class);processor.setPhotoRecognition(recognition);
        var raw=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Result(com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status.INVALID_RESPONSE,com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,"","batch","asset",1,"a".repeat(64),"",List.of());when(recognition.current("journey","user")).thenReturn(List.of(new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.View("photo",2,"NEEDS_RETAKE","",raw,"找裤子")));when(recognition.pending("journey","user")).thenReturn(true);
        var op=new StorefrontTurnStore.Operation("journey","request","MESSAGE",json.writeValueAsString(new StorefrontMessageProcessor.MessagePayload("帮我搭配一条裤子","",List.of())),"user");processor.execute(op,"worker");
        var reply=org.mockito.ArgumentCaptor.forClass(Object.class);verify(turns).completeOperation(eq(op),eq("worker"),eq(200),reply.capture(),any());org.assertj.core.api.Assertions.assertThat(((LocalChatController.MessageView)reply.getValue()).text()).contains("没有得到可用","重新识别").doesNotContain("有分歧","识别卡");verifyNoInteractions(ingress);
    }
    @Test void savedInventoryDirectionDoesNotReuploadAndPendingQuestionStopsPlanner()throws Exception {
        var json=new ObjectMapper();var turns=mock(StorefrontTurnStore.class);var ingress=mock(LocalChatIngressService.class);var assets=mock(LocalImageAssetStore.class);var processor=new StorefrontMessageProcessor(ingress,assets,turns,json);var workflow=mock(com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.class);processor.setPhotoRecognition(workflow);var analyzer=mock(com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.class);processor.setPhotoAnalyzer(analyzer);
        var evidence=new com.example.ykdsummer.ai.service.PhotoGarmentEvidence("BLACK","TOP","LOOSE","",java.math.BigDecimal.ONE,java.math.BigDecimal.ONE,List.of(),"MODEL",null,"NEEDS_CONFIRMATION","色彩不确定","UNRESOLVED","BLACK",List.of("WHITE"),List.of("COLOR"));var g=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Garment("g","TOP","BLACK","PRINTED","黑白图案上衣","",java.math.BigDecimal.ONE,"LOOSE",java.math.BigDecimal.ONE,evidence);
        var inventory=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Result(com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status.NEEDS_DIRECTION,com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,"","batch","asset",1,"a".repeat(64),"",List.of(g));var pending=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Result(com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION,inventory.schemaVersion(),"","batch","asset",1,inventory.contentHash(),"",List.of(g));var v=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.View("photo",2,"NEEDS_DIRECTION","",inventory,"不要红裤子");var next=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.View("photo",3,"NEEDS_CONFIRMATION","",pending,"不要红裤子");when(workflow.current("journey","user")).thenReturn(List.of(v),List.of(next));when(workflow.pending("journey","user")).thenReturn(true);when(analyzer.resolveDirection(eq("user"),eq("request"),anyString(),eq(inventory))).thenReturn(pending);
        var op=new StorefrontTurnStore.Operation("journey","request","MESSAGE",json.writeValueAsString(new StorefrontMessageProcessor.MessagePayload("帮我找裤子","",List.of())),"user");processor.execute(op,"worker");verify(workflow).finishDirection(eq("journey"),eq("user"),eq("photo"),eq(3),contains("不要红裤子"),eq(pending));verifyNoInteractions(assets,ingress);var reply=org.mockito.ArgumentCaptor.forClass(Object.class);verify(turns).completeOperation(eq(op),eq("worker"),eq(200),reply.capture(),any());org.assertj.core.api.Assertions.assertThat(((LocalChatController.MessageView)reply.getValue()).text()).contains("上衣主要是什么颜色").doesNotContain("识别卡");
    }

    @Test void textDirectionReplyReusesTheSavedPhotoInsteadOfBlockingOnColorConfirmation()throws Exception {
        var json=new ObjectMapper();var turns=mock(StorefrontTurnStore.class);var ingress=mock(LocalChatIngressService.class);var assets=mock(LocalImageAssetStore.class);var processor=new StorefrontMessageProcessor(ingress,assets,turns,json);var recognition=mock(com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.class);processor.setPhotoRecognition(recognition);
        var result=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Result(com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status.NEEDS_DIRECTION,com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,"","batch","asset",1,"a".repeat(64),"",List.of());var v=new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.View("photo",2,"NEEDS_DIRECTION","",result,"春天通勤");when(recognition.current("journey","user")).thenReturn(List.of(v));var image=mock(LocalImageAssetStore.StoredImage.class);when(image.mediaType()).thenReturn("image/png");when(recognition.image("journey","user","photo")).thenReturn(image);when(assets.readBytes(image)).thenReturn(new byte[]{1,2});when(ingress.submit(eq("user"),anyString(),anyList(),eq("request"))).thenAnswer(a->{org.assertj.core.api.Assertions.assertThat((String)a.getArgument(1)).contains("春天通勤","配上装");org.assertj.core.api.Assertions.assertThat((List<?>)a.getArgument(2)).hasSize(1);return new com.example.ykdsummer.bot.service.ILinkReply.Text("仅采用下装");});
        var payload=new StorefrontMessageProcessor.MessagePayload("配上装","",List.of());var op=new StorefrontTurnStore.Operation("journey","request","MESSAGE",json.writeValueAsString(payload),"user");processor.execute(op,"worker");verify(recognition).prepareRetry("journey","user","photo",2);verify(ingress).submit(eq("user"),anyString(),anyList(),eq("request"));
    }
    @Test void pendingPhotoStopsTextSearchBeforeAnyModelOrGuide()throws Exception {
        var json=new ObjectMapper();var turns=mock(StorefrontTurnStore.class);var ingress=mock(LocalChatIngressService.class);
        var processor=new StorefrontMessageProcessor(ingress,mock(LocalImageAssetStore.class),turns,json);var recognition=mock(com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.class);processor.setPhotoRecognition(recognition);var guide=mock(StorefrontVisualGuideService.class);processor.setVisualGuide(guide);
        when(recognition.pending("journey","user")).thenReturn(true);var payload=new StorefrontMessageProcessor.MessagePayload("继续推荐","",List.of());var op=new StorefrontTurnStore.Operation("journey","request","MESSAGE",json.writeValueAsString(payload),"user");processor.execute(op,"worker");
        verifyNoInteractions(ingress,guide);verify(turns).completeOperation(eq(op),eq("worker"),eq(200),any(LocalChatController.MessageView.class),any(StorefrontAgentController.TimelineMessage.class));
    }
    @Test void photoConfirmationContinuationPreservesOriginalTargetAndSkipsReidentification()throws Exception {
        var json=new ObjectMapper();var turns=mock(StorefrontTurnStore.class);var ingress=mock(LocalChatIngressService.class);var processor=new StorefrontMessageProcessor(ingress,mock(LocalImageAssetStore.class),turns,json);
        var recognition=mock(com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.class);processor.setPhotoRecognition(recognition);var refs=mock(com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore.class);processor.setTemporaryReferences(refs);var guide=mock(StorefrontVisualGuideService.class);processor.setVisualGuide(guide);
        var payload=new StorefrontMessageProcessor.MessagePayload("继续找蓝色裤子","",List.of(),"PHOTO_RECOGNITION_CONTINUE","photo:2","");var op=new StorefrontTurnStore.Operation("journey","request","MESSAGE",json.writeValueAsString(payload),"user");
        var result=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Result(com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,"","","asset",1,"a".repeat(64),"青色上衣",List.of());when(recognition.get("journey","user","photo")).thenReturn(new com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.View("photo",2,"READY","",result,"找蓝色裤子"));
        when(guide.continuationScope(op)).thenAnswer(a->com.example.ykdsummer.fashion.application.VisualRecommendationContext.open(new com.example.ykdsummer.fashion.application.VisualRecommendationContext.State(Set.of(),g->true,"DAILY",new com.example.ykdsummer.fashion.application.VisualRecommendationContext.Facts(Map.of("category","BOTTOM","color","BLUE"),null,false))));
        when(ingress.submit(eq("user"),anyString(),anyList(),eq("request"))).thenAnswer(a->{org.assertj.core.api.Assertions.assertThat(com.example.ykdsummer.fashion.application.VisualRecommendationContext.facts().query()).containsEntry("color","BLUE");org.assertj.core.api.Assertions.assertThat((List<?>)a.getArgument(2)).isEmpty();return new com.example.ykdsummer.bot.service.ILinkReply.Text("继续按蓝色找裤子");});
        processor.execute(op,"worker");verify(guide,never()).handle(any(),any(),any());verify(refs).remember("user",result);verify(guide).continuationScope(op);
    }
    @Test void semanticMessageUsesDirectMessageResponseSoWebChatRendersTextImagesAndActions()throws Exception {
        var json=new ObjectMapper();var turns=mock(StorefrontTurnStore.class);var ingress=mock(LocalChatIngressService.class);
        var processor=spy(new StorefrontMessageProcessor(ingress,mock(LocalImageAssetStore.class),turns,json));
        var guide=mock(StorefrontVisualGuideService.class);processor.setVisualGuide(guide);
        var action=new QuickAction("VISUAL_APPROVE|version|0","换成白色");
        var original=new LocalChatController.AttachmentView("候选","image/png","data:image/png;base64,AQI=",1,null);
        var stored=new LocalChatController.AttachmentView("候选","image/png","/api/storefront/timeline-assets/asset/1",1,null);
        var response=new LocalChatController.MessageView("MIXED","真实候选",List.of(stored),List.of(action));
        var payload=new StorefrontMessageProcessor.MessagePayload("找上衣","TOPS",List.of());
        var op=new StorefrontTurnStore.Operation("journey","version","MESSAGE",json.writeValueAsString(payload),"user");
        when(guide.handle(op,"找上衣",StorefrontScenario.TOPS)).thenReturn(Optional.of(new StorefrontVisualGuideService.Result(
            new LocalChatController.MessageView("MIXED","真实候选",List.of(original),List.of(action)))));
        doReturn(List.of(stored)).when(processor).persistReplyAttachments("journey","version",List.of(original));
        processor.execute(op,"worker");
        verify(turns).completeOperation(eq(op),eq("worker"),eq(200),eq(response),any(StorefrontAgentController.TimelineMessage.class),eq(StorefrontTurnStore.WorkflowTransition.none()));
        verifyNoInteractions(ingress);
    }
}
