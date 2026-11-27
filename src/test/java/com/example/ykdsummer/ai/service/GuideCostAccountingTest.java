package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.metadata.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class GuideCostAccountingTest {
    AiCostLedger ledger=mock(AiCostLedger.class); ChatModel chat=mock(ChatModel.class);
    AiCostLedger.Ticket ticket=new AiCostLedger.Ticket("call","owner","journey",BigDecimal.ONE,"fixture");
    GuideCostAccounting accounting=new GuideCostAccounting(ledger,BigDecimal.ONE,BigDecimal.TEN,BigDecimal.TEN,"priced-model","fixture","fixture-only");
    Prompt prompt(){return new Prompt("bounded text",OpenAiChatOptions.builder().model("priced-model").maxTokens(20).build());}
    void prepare(){when(chat.getDefaultOptions()).thenReturn(OpenAiChatOptions.builder().model("priced-model").build());when(ledger.reserve(anyString(),anyString(),anyString(),anyString(),anyString(),anyString(),any(),any(),anyString())).thenReturn(ticket);}
    @Test void scopeAndReservationAreCapturedBeforeWorkerProviderDispatch()throws Exception {
        prepare(); when(chat.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(),ChatResponseMetadata.builder().model("priced-model").id("provider-request")
            .usage(new DefaultUsage(10,20,30)).build()));
        try(var executor=Executors.newSingleThreadExecutor();var scope=RecommendationPreferenceContext.open("owner","journey","request")) {
            accounting.submit(executor,chat,prompt(),"GUIDE").get(2,TimeUnit.SECONDS);
        }
        var order=inOrder(ledger,chat);order.verify(ledger).reserve(eq("owner"),eq("journey"),eq("request"),eq("GUIDE"),eq("priced-model"),eq("fixture"),any(),any(),eq("fixture-only"));
        order.verify(ledger).submitted(ticket);order.verify(chat).call(any(Prompt.class));
        verify(ledger).reported(eq(ticket),eq(new BigDecimal("0.000210")),eq(10L),eq(20L),anyLong(),eq("provider-request"));
    }
    @Test void rejectedExecutorRefundsOnlyUnsubmittedReservation() {
        prepare(); var executor=Executors.newSingleThreadExecutor();executor.shutdown();
        try(var scope=RecommendationPreferenceContext.open("owner","journey","request")){
            assertThatThrownBy(()->accounting.submit(executor,chat,prompt(),"GUIDE")).isInstanceOf(RejectedExecutionException.class);
        }
        verify(ledger).notSubmitted(ticket);verify(ledger,never()).submitted(any());verify(chat,never()).call(any(Prompt.class));
    }
    @Test void absentProviderUsageIsUnknownNotFree()throws Exception {
        prepare();when(chat.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of()));
        try(var executor=Executors.newSingleThreadExecutor();var scope=RecommendationPreferenceContext.open("owner","journey","request")){
            accounting.submit(executor,chat,prompt(),"GUIDE").get(2,TimeUnit.SECONDS);
        }
        verify(ledger).unknown(eq(ticket),anyLong());verify(ledger,never()).reported(any(),any(),anyLong(),anyLong(),anyLong(),anyString());
    }
    @Test void exhaustedBudgetPreventsProviderCall() {
        prepare();when(ledger.reserve(anyString(),anyString(),anyString(),anyString(),anyString(),anyString(),any(),any(),anyString())).thenThrow(new IllegalStateException("budget"));
        try(var executor=Executors.newSingleThreadExecutor();var scope=RecommendationPreferenceContext.open("owner","journey","request")){
            assertThatThrownBy(()->accounting.submit(executor,chat,prompt(),"GUIDE")).isInstanceOf(IllegalStateException.class);
        }
        verify(chat,never()).call(any(Prompt.class));
    }
    @Test void pricingMismatchOrMissingOwnerCannotAuthorizeSpend() {
        prepare(); try(var executor=Executors.newSingleThreadExecutor()){
            assertThatThrownBy(()->accounting.submit(executor,chat,prompt(),"GUIDE")).isInstanceOf(IllegalStateException.class);
            try(var scope=RecommendationPreferenceContext.open("owner","journey","request")){
                when(chat.getDefaultOptions()).thenReturn(OpenAiChatOptions.builder().model("other-model").build());
                assertThatThrownBy(()->accounting.submit(executor,chat,prompt(),"GUIDE")).isInstanceOf(IllegalStateException.class);
            }
        }
        verifyNoInteractions(ledger);
    }
}
