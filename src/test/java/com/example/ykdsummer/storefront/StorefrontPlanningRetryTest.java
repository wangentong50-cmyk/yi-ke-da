package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.orchestration.AgentGuideTurnOutcome;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.*;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StorefrontPlanningRetryTest {
    final ObjectMapper json=new ObjectMapper();final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final StorefrontTurnStore turns=new StorefrontTurnStore(jdbc,mock(TransactionTemplate.class),json);
    final StorefrontTurnStore.Operation op=new StorefrontTurnStore.Operation("journey","retry-request","WORKFLOW","{}","owner");
    void lease(){when(jdbc.query(contains("SELECT attempt_count"),any(RowMapper.class),any(),any(),any())).thenReturn(List.of(2));}
    @Test void missingLeaseDoesNotAdvertiseAWorkingRetry(){assertThat(turns.markPlanningRetry(op,"worker")).isFalse();verify(jdbc,never()).update(anyString(),any(Object[].class));}
    @Test void onlyTheCurrentLeaseCanMarkAPlanningFailure(){
        lease();when(jdbc.update(anyString(),any(Object[].class))).thenReturn(1);assertThat(turns.markPlanningRetry(op,"worker")).isTrue();
        verify(jdbc).update(argThat(s->s.contains("j.scoped_user_id=?")&&s.contains("r.attempt_count=?")&&s.contains("r.lease_until>CURRENT_TIMESTAMP")&&s.contains("internalPlanningRetry")),eq("journey"),eq("retry-request"),eq("owner"),eq("worker"),eq(2));
    }
    @Test void arbitraryForeignOrUnmarkedRequestsCannotBeReplayed(){
        assertThatThrownBy(()->turns.planningRetryPayload(op,"worker","ab0bd89d-94ad-4a51-9998-c70e93a3bf7a")).hasMessageContaining("不可重试");verify(jdbc,never()).update(anyString(),any(Object[].class));
        var call=mockingDetails(jdbc).getInvocations().iterator().next();assertThat(call.getArgument(0).toString()).contains("j.scoped_user_id=?","failed.status='COMPLETE'","internalPlanningRetry","original.request_kind='MESSAGE'");
    }
    @Test void retryUsesTheExactServerPayloadIncludingQuoteAndKeepsTheHashedPayloadUntouched(){
        String raw="{\"prompt\":\"保留上衣找浅色裤子\",\"quote\":{\"kind\":\"RESULT_IMAGE\",\"modelAssetId\":\"original\",\"modelVersion\":2}}";
        when(jdbc.query(contains("SELECT original.request_id"),any(RowMapper.class),any(),any(),any())).thenReturn(List.of(Map.of("root","original-request","payload",raw)));lease();when(jdbc.update(anyString(),any(Object[].class))).thenReturn(1);
        assertThat(turns.planningRetryPayload(op,"worker","ab0bd89d-94ad-4a51-9998-c70e93a3bf7a")).isEqualTo(raw);
        assertThat(mockingDetails(jdbc).getInvocations()).allSatisfy(c->assertThat(c.getArgument(0).toString()).doesNotContain("SET payload_json","request_hash="));
    }
    @Test void stolenLeaseDoesNotReturnAReusablePayload(){
        when(jdbc.query(contains("SELECT original.request_id"),any(RowMapper.class),any(),any(),any())).thenReturn(List.of(Map.of("root","original-request","payload","{}")));lease();
        assertThatThrownBy(()->turns.planningRetryPayload(op,"worker","ab0bd89d-94ad-4a51-9998-c70e93a3bf7a")).hasMessageContaining("已变化");
    }
    @Test void privateRetryMetadataIsNotExposedAsBrowserProgress()throws Exception{
        var raw=json.readTree("{\"stage\":\"SEARCH\",\"internalPlanningRetry\":true,\"internalPlanningRetryRoot\":\"private-request\",\"internalGarmentTask\":{}}");var view=StorefrontTurnStore.publicProgress(raw);
        assertThat(view.size()).isEqualTo(1);assertThat(view.path("stage").asText()).isEqualTo("SEARCH");assertThat(raw.size()).isEqualTo(4);
    }
    @Test void planningFailureIsTypedAndDoesNotLeakIntoTheNextTurn(){
        try(var scope=AgentGuideTurnOutcome.open()){assertThat(scope.planningFailed()).isFalse();AgentGuideTurnOutcome.planningFailed();assertThat(scope.planningFailed()).isTrue();}
        try(var scope=AgentGuideTurnOutcome.open()){assertThat(scope.planningFailed()).isFalse();}
    }
    @Test void retriedImagesUseTheWorkflowEnvelopeExpectedByTheBrowser(){
        var view=new com.example.ykdsummer.localchat.LocalChatController.MessageView("TEXT","原要求已恢复",List.of(),List.of());
        var retry=new StorefrontTurnStore.Operation("journey","request","MESSAGE_RETRY","{}","owner");
        var wrapped=(StorefrontAgentController.WorkflowView)StorefrontTurnStore.operationResponse(retry,view);assertThat(wrapped.reply()).isSameAs(view);assertThat(wrapped.accepted()).isTrue();
        assertThat(StorefrontTurnStore.operationResponse(op,view)).isSameAs(view);
    }
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void failedPlanningAdvertisesTheSameRetryForTextAndQuotedImages(boolean quoted)throws Exception{
        var turnStore=mock(StorefrontTurnStore.class);var ingress=mock(com.example.ykdsummer.localchat.LocalChatIngressService.class);var assets=mock(com.example.ykdsummer.ai.service.LocalImageAssetStore.class);
        var processor=new StorefrontMessageProcessor(ingress,assets,turnStore,json);var reference=quoted?new StorefrontImageQuoteService.Reference(new StorefrontImageQuoteService.Selector("source","assistant",0,0),"RESULT_IMAGE","引用图","/private","a".repeat(64),"original-image",1,"","衣物资料"):null;
        var payload=new StorefrontMessageProcessor.MessagePayload("保留上衣找浅色裤子","",List.of(),"","","",StorefrontPhotoPurpose.AUTO,reference);
        var operation=new StorefrontTurnStore.Operation("journey","retry-request","MESSAGE",json.writeValueAsString(payload),"owner");
        when(turnStore.markPlanningRetry(operation,"worker")).thenReturn(true);
        if(quoted){
            var quotes=mock(StorefrontImageQuoteService.class);org.springframework.test.util.ReflectionTestUtils.setField(processor,"imageQuotes",quotes);
            var stored=mock(com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage.class);when(stored.assetId()).thenReturn("original-image");when(stored.version()).thenReturn(1);when(quotes.activate(eq("journey"),eq("owner"),any())).thenReturn(stored);
            when(ingress.submitQuoted(eq("owner"),anyString(),eq(stored),eq("retry-request"))).thenAnswer(i->{AgentGuideTurnOutcome.planningFailed();return new com.example.ykdsummer.bot.service.ILinkReply.Text("暂时没法继续");});
        }else when(ingress.submit(eq("owner"),anyString(),anyList(),eq("retry-request"))).thenAnswer(i->{AgentGuideTurnOutcome.planningFailed();return new com.example.ykdsummer.bot.service.ILinkReply.Text("暂时没法继续");});
        processor.execute(operation,"worker");var response=org.mockito.ArgumentCaptor.forClass(Object.class);verify(turnStore).completeOperation(eq(operation),eq("worker"),eq(200),response.capture(),any(),any());
        var view=(com.example.ykdsummer.localchat.LocalChatController.MessageView)response.getValue();assertThat(view.actions()).singleElement().satisfies(a->assertThat(a.id()).isEqualTo("MESSAGE_RETRY|retry-request"));
        assertThat(view.text()).contains("暂时没法继续"); // Preserve the actual reason or attribute question alongside the retry.
    }
}
