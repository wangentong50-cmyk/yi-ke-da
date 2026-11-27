package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.orchestration.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.*;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StorefrontQuoteSelectionTest {
    final ObjectMapper json=new ObjectMapper();final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final StorefrontTurnStore turns=new StorefrontTurnStore(jdbc,mock(TransactionTemplate.class),json);
    final String source="ab0bd89d-94ad-4a51-9998-c70e93a3bf7a";
    final StorefrontTurnStore.Operation op=new StorefrontTurnStore.Operation("journey","current-request","WORKFLOW","{\"original\":true}","owner");
    void lease(){when(jdbc.query(contains("SELECT attempt_count"),any(RowMapper.class),any(),any(),any())).thenReturn(List.of(2));}
    void saved(){when(jdbc.query(contains("SELECT JSON_UNQUOTE(JSON_EXTRACT(r.progress_json"),any(RowMapper.class),any(),any(),any(),any())).thenReturn(List.of("{\"prompt\":\"原要求\"}"));}
    @Test void clarificationIsNotAPlanningFailureAndDoesNotLeakToTheNextTurn(){
        try(var scope=AgentGuideTurnOutcome.open()){
            AgentGuideTurnOutcome.planningFailed();AgentGuideTurnOutcome.requireQuoteSelection(List.of(new QuotedImageContext.SelectionChoice(1,"蓝裤"),new QuotedImageContext.SelectionChoice(2,"灰裤")));
            assertThat(scope.planningFailed()).isFalse();assertThat(scope.quoteChoices()).hasSize(2);assertThat(scope.action()).isEqualTo("CLARIFY_QUOTE_SELECTION");
        }
        try(var scope=AgentGuideTurnOutcome.open()){assertThat(scope.quoteChoices()).isEmpty();}
    }
    @Test void noLeaseOrInvalidChoiceListsCannotAdvertiseUsableButtons(){
        assertThat(turns.markQuoteSelection(op,"worker",List.of(1,2))).isFalse();
        for(var bad:List.of(List.of(1),List.of(1,1),List.of(0,2),List.of(1,5)))assertThat(turns.markQuoteSelection(op,"worker",bad)).isFalse();
        verify(jdbc,never()).update(anyString(),any(Object[].class));
    }
    @Test void choicesAndOriginalPayloadAreSavedBehindTheCurrentLease(){
        lease();when(jdbc.update(anyString(),any(Object[].class))).thenReturn(1);
        assertThat(turns.markQuoteSelection(op,"worker",List.of(1,3))).isTrue();
        verify(jdbc).update(argThat(s->s.contains("internalQuoteChoices")&&s.contains("internalQuoteSelectionPayload")&&s.contains("r.lease_until>CURRENT_TIMESTAMP")&&s.contains("j.scoped_user_id=?")),eq("[1,3]"),eq(op.payloadJson()),eq("journey"),eq("current-request"),eq("owner"),eq("worker"),eq(2));
    }
    @Test void foreignExpiredOrUnofferedSourcesNeverYieldAPayload(){
        assertThatThrownBy(()->turns.quoteSelectionPayload(op,"worker",source,2)).hasMessageContaining("已过期");
        var call=mockingDetails(jdbc).getInvocations().iterator().next();assertThat(call.getArgument(0).toString()).contains("j.scoped_user_id=?","r.status='COMPLETE'","JSON_CONTAINS","internalQuoteChoices");
        verify(jdbc,never()).update(anyString(),any(Object[].class));
    }
    @Test void doubleChoiceAndStolenLeaseCannotLaunchTheOriginalRequestAgain(){
        saved();lease();assertThatThrownBy(()->turns.quoteSelectionPayload(op,"worker",source,2)).hasMessageContaining("已经提交");
    }
    @Test void onlyTheSelectedServerReferenceIsResumedWithoutInventingTryonAuthorization()throws Exception{
        var store=mock(StorefrontTurnStore.class);var ingress=mock(com.example.ykdsummer.localchat.LocalChatIngressService.class);var assets=mock(com.example.ykdsummer.ai.service.LocalImageAssetStore.class);
        var processor=spy(new StorefrontMessageProcessor(ingress,assets,store,json));
        var a=new StorefrontImageQuoteService.Reference(new StorefrontImageQuoteService.Selector("source-a","assistant",0,0),"CATALOG_ITEM","蓝裤","/private","a".repeat(64),"image-a",1,"pants-a","facts");
        var b=new StorefrontImageQuoteService.Reference(new StorefrontImageQuoteService.Selector("source-b","assistant",0,0),"CATALOG_ITEM","灰裤","/private","b".repeat(64),"image-b",2,"pants-b","facts");
        var original=new StorefrontMessageProcessor.MessagePayload("搭配这件，不要试穿","",List.of(),"","","",StorefrontPhotoPurpose.AUTO,null,List.of(a,b));
        when(store.quoteSelectionPayload(op,"worker",source,2)).thenReturn(json.writeValueAsString(original));
        doNothing().when(processor).execute(any(),anyString());processor.resumeQuoteSelection(op,"worker",source,2);
        var captured=org.mockito.ArgumentCaptor.forClass(StorefrontTurnStore.Operation.class);verify(processor).execute(captured.capture(),eq("worker"));
        var next=json.readValue(captured.getValue().payloadJson(),StorefrontMessageProcessor.MessagePayload.class);
        assertThat(next.references()).containsExactly(b);assertThat(next.prompt()).startsWith(original.prompt()).contains("图2");assertThat(next.workflowAction()).isEmpty();assertThat(captured.getValue().requestId()).isEqualTo(op.requestId());
    }
    @Test void quoteSelectionMetadataIsNotExposedInPublicProgress()throws Exception{
        var original=json.readTree("{\"stage\":\"DONE\",\"internalQuoteChoices\":[1,2],\"internalQuoteSelectionPayload\":\"private\",\"internalQuoteSelectedRequest\":\"request\",\"internalQuoteSelectedImage\":2}");
        assertThat(StorefrontTurnStore.publicProgress(original).size()).isEqualTo(1);assertThat(original.size()).isEqualTo(5);
    }
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"TOP","BOTTOM"})
    void channelReturnsRealChoiceButtonsInsteadOfReplacingClarificationWithRetry(String role)throws Exception{
        var store=mock(StorefrontTurnStore.class);var ingress=mock(com.example.ykdsummer.localchat.LocalChatIngressService.class);var assets=mock(com.example.ykdsummer.ai.service.LocalImageAssetStore.class);
        var processor=new StorefrontMessageProcessor(ingress,assets,store,json);var quotes=mock(StorefrontImageQuoteService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(processor,"imageQuotes",quotes);
        var references=new ArrayList<StorefrontImageQuoteService.Reference>();
        for(int index=1;index<=2;index++)references.add(new StorefrontImageQuoteService.Reference(new StorefrontImageQuoteService.Selector("source-"+index,"assistant",0,0),"CATALOG_ITEM","款式"+index,"/private","a".repeat(64),"image-"+index,1,"candidate-"+index,"facts"));
        when(quotes.activate(eq("journey"),eq("owner"),any(),eq(false))).thenAnswer(i->{var ref=(StorefrontImageQuoteService.Reference)i.getArgument(2);var image=mock(com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage.class);when(image.assetId()).thenReturn(ref.modelAssetId());when(image.version()).thenReturn(1);return image;});
        when(quotes.outfit(eq("journey"),eq("owner"),any())).thenAnswer(i->{var ref=(StorefrontImageQuoteService.Reference)i.getArgument(2);return List.of(new com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,ref.candidateCode(),ref.name(),role,role,"BLUE","public",ref.modelAssetId(),1));});
        when(ingress.submitQuoted(eq("owner"),anyString(),anyList(),eq("request"))).thenAnswer(i->{AgentGuideTurnOutcome.requireQuoteSelection(QuotedImageContext.selectionChoices());return new com.example.ykdsummer.bot.service.ILinkReply.Text(QuotedImageContext.selectionQuestion());});
        var payload=new StorefrontMessageProcessor.MessagePayload("请用引用的衣服","",List.of(),"","","",StorefrontPhotoPurpose.AUTO,null,references);
        var operation=new StorefrontTurnStore.Operation("journey","request","MESSAGE",json.writeValueAsString(payload),"owner");
        when(store.markQuoteSelection(operation,"worker",List.of(1,2))).thenReturn(true);
        processor.execute(operation,"worker");
        var result=org.mockito.ArgumentCaptor.forClass(Object.class);verify(store).completeOperation(eq(operation),eq("worker"),eq(200),result.capture(),any(),any());
        var reply=(com.example.ykdsummer.localchat.LocalChatController.MessageView)result.getValue();
        assertThat(reply.actions()).extracting(com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction::id).containsExactly("QUOTE_CHOOSE|request|1","QUOTE_CHOOSE|request|2");
        verify(store,never()).markPlanningRetry(any(),anyString());
    }
}
