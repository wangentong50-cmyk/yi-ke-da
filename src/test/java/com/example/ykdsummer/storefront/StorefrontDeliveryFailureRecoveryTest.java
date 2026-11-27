package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.orchestration.AgentGuideTurnOutcome;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.localchat.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StorefrontDeliveryFailureRecoveryTest {
    byte[] png()throws Exception{var out=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(4,4,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",out);return out.toByteArray();}
    @Test void anInvalidSecondCandidateCannotPublishTheFirstImageOrErasePreviousResults()throws Exception{
        var f=new StorefrontDeliveryContextTest.Fixture();var first=f.candidate("charcoal","CHARCOAL","FULL_LENGTH");var second=f.candidate("black","BLACK","FULL_LENGTH");
        var negative=new ColorConstraint("PANTS","BLACK",ColorConstraint.Operation.EXCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.SHADE,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.JOURNEY,"不选黑色");when(f.policies.load("user","journey")).thenReturn(new EffectiveColorPolicy(List.of(negative)));
        var turns=mock(StorefrontTurnStore.class);var ingress=mock(LocalChatIngressService.class);var assets=mock(LocalImageAssetStore.class);var json=new ObjectMapper();var processor=new StorefrontMessageProcessor(ingress,assets,turns,json);org.springframework.test.util.ReflectionTestUtils.setField(processor,"candidatePresentation",f.service);
        var op=new StorefrontTurnStore.Operation("journey","request","MESSAGE",json.writeValueAsString(new StorefrontMessageProcessor.MessagePayload("找裤子","",List.of())),"user");when(turns.markPlanningRetry(op,"worker")).thenReturn(true);
        when(ingress.submit(eq("user"),anyString(),anyList(),eq("request"))).thenReturn(new ILinkReply.ImageBatch(List.of(png(),png()),"找到两条裤子",List.of("灰裤","黑裤"),List.of(1,2),List.of(first.selectionAction(),second.selectionAction())));
        processor.execute(op,"worker");var body=org.mockito.ArgumentCaptor.forClass(Object.class);verify(turns).completeOperation(eq(op),eq("worker"),eq(200),body.capture(),any(),any());
        var view=(LocalChatController.MessageView)body.getValue();assertThat(view.text()).contains("之前的结果已保留").doesNotContain("服务暂时没有响应");assertThat(view.attachments()).isEmpty();assertThat(view.actions()).singleElement().satisfies(a->assertThat(a.id()).isEqualTo("MESSAGE_RETRY|request"));verifyNoInteractions(assets);
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void boundTaskRetryIsReadOnlyAndNeverReplaysAPaidPlan(boolean paid)throws Exception{
        var turns=mock(StorefrontTurnStore.class);var ingress=mock(LocalChatIngressService.class);var assets=mock(LocalImageAssetStore.class);var json=new ObjectMapper();var processor=new StorefrontMessageProcessor(ingress,assets,turns,json);
        var delivery=mock(StorefrontCandidatePresentation.class);org.springframework.test.util.ReflectionTestUtils.setField(processor,"candidatePresentation",delivery);when(delivery.captureAll(anyString(),anyString(),anyList())).thenThrow(new StorefrontCandidatePresentation.DeliveryRejected("DELIVERY_POLICY_CHANGED","颜色条件已变化"));
        var store=mock(StorefrontGarmentTaskStore.class);org.springframework.test.util.ReflectionTestUtils.setField(processor,"garmentTasks",store);
        var fixed=new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,"top","原上衣","TOP","T_SHIRT","WHITE","public","asset",1);
        var task=new GarmentTaskContract("task",3,"user","journey","request",List.of(fixed),new LlmToolRoutePlanner.Constraints("PANTS",Set.of(),Set.of(),List.of(),List.of(new FashionGarmentRequirement("BOTTOM","PANTS","裤子",List.of()))));when(store.byRequest("user","journey","request")).thenReturn(Optional.of(task));
        var op=new StorefrontTurnStore.Operation("journey","request","MESSAGE",json.writeValueAsString(new StorefrontMessageProcessor.MessagePayload("保留上衣找裤子","",List.of())),"user");
        when(ingress.submit(eq("user"),anyString(),anyList(),eq("request"))).thenAnswer(i->{
            if(paid)AgentGuideTurnOutcome.complete(new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of("try_on_quoted_outfit"),"","TRY_ON","TRY_ON",Set.of(),List.of(),"EXTERNAL_CANDIDATE","OUTFIT",task.conditions(),List.of(),true,1));
            return new ILinkReply.ImageBatch(List.of(png()),"裤子",List.of("裤子"),List.of(1),List.of(com.example.ykdsummer.ai.model.AiArtifact.SelectionAction.catalogCandidate("batch","pants",1)));
        });
        processor.execute(op,"worker");var response=org.mockito.ArgumentCaptor.forClass(Object.class);verify(turns).completeOperation(eq(op),eq("worker"),eq(200),response.capture(),any(),any());var view=(LocalChatController.MessageView)response.getValue();
        if(paid){assertThat(view.actions()).isEmpty();verify(store,never()).byRequest(anyString(),anyString(),anyString());}else assertThat(view.actions()).singleElement().satisfies(a->assertThat(a.id()).isEqualTo("GARMENT_RETRY|request|3"));
        verify(store,never()).clearActive();verifyNoInteractions(assets);verify(turns,never()).markPlanningRetry(any(),anyString());
    }
}
