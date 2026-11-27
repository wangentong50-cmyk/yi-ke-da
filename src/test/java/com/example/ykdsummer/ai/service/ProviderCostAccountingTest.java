package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.*;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ProviderCostAccountingTest {
    @Test void primaryImageHostKeepsItsCaseInsensitiveContract(){
        String prefix="app.ai.cost-ledger.profiles.image_edit.";
        env.withProperty(prefix+"model","primary-image").withProperty(prefix+"host","api.test").withProperty(prefix+"pricing-source","fixture-only").withProperty(prefix+"attempt-ceiling","1").withProperty(prefix+"billing","FLAT_RECEIPT").withProperty(prefix+"flat-price","0.5");
        setup();try(var scope=RecommendationPreferenceContext.open("owner","journey","request");var a=accounting.begin(ProviderCostAccounting.Capability.IMAGE_EDIT,"primary-image","API.TEST","logical")){a.submitted();a.flatReceipt("receipt");}
        verify(ledger).reported(eq(ticket),eq(new BigDecimal("0.5")),eq(0L),eq(0L),anyLong(),eq("receipt"));
    }
    @Test void imageFallbackRequiresItsOwnMatchingPricingContract(){
        String prefix="app.ai.cost-ledger.fallback-profiles.image_edit.";
        env.withProperty(prefix+"model","tt-image-2").withProperty(prefix+"host","api.lk888.ai").withProperty(prefix+"pricing-source","fixture-only").withProperty(prefix+"attempt-ceiling","1").withProperty(prefix+"billing","FLAT_RECEIPT").withProperty(prefix+"flat-price","0.5");
        setup();try(var scope=RecommendationPreferenceContext.open("owner","journey","request");var a=accounting.begin(ProviderCostAccounting.Capability.IMAGE_EDIT,"tt-image-2","api.lk888.ai","logical")){a.submitted();a.flatReceipt("receipt");}
        verify(ledger).reported(eq(ticket),eq(new BigDecimal("0.5")),eq(0L),eq(0L),anyLong(),eq("receipt"));
        try(var scope=RecommendationPreferenceContext.open("owner","journey","request")){assertThatThrownBy(()->accounting.begin(ProviderCostAccounting.Capability.IMAGE_EDIT,"tt-image-2","other.test","logical")).isInstanceOf(IllegalStateException.class);}
    }
    AiCostLedger ledger=mock(AiCostLedger.class);
    AiCostLedger.Ticket ticket=new AiCostLedger.Ticket("id","owner","journey",BigDecimal.ONE,"fixture");
    MockEnvironment env=new MockEnvironment().withProperty("app.ai.cost-ledger.currency","fixture")
        .withProperty("app.ai.cost-ledger.journey-limit","10")
        .withProperty("app.ai.cost-ledger.profiles.chat.model","model")
        .withProperty("app.ai.cost-ledger.profiles.chat.host","api.test")
        .withProperty("app.ai.cost-ledger.profiles.chat.pricing-source","fixture-only")
        .withProperty("app.ai.cost-ledger.profiles.chat.attempt-ceiling","1")
        .withProperty("app.ai.cost-ledger.profiles.chat.billing","TOKENS")
        .withProperty("app.ai.cost-ledger.profiles.chat.input-price-per-million","1")
        .withProperty("app.ai.cost-ledger.profiles.chat.output-price-per-million","2");
    ProviderCostAccounting accounting=new ProviderCostAccounting(ledger,env,new ObjectMapper());
    @BeforeEach void setup(){when(ledger.reserve(anyString(),anyString(),anyString(),anyString(),anyString(),anyString(),any(),any(),anyString(),anyString())).thenReturn(ticket);
        when(ledger.reported(any(),any(),anyLong(),anyLong(),anyLong(),anyString())).thenReturn(true);}
    @Test void missingScopeOrUnpricedProviderCannotReserve(){
        assertThatThrownBy(()->accounting.begin(ProviderCostAccounting.Capability.CHAT,"model","api.test")).isInstanceOf(IllegalStateException.class);
        try(var scope=RecommendationPreferenceContext.open("owner","journey","request")){
            assertThatThrownBy(()->accounting.begin(ProviderCostAccounting.Capability.CHAT,"other","api.test")).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(()->accounting.begin(ProviderCostAccounting.Capability.CHAT,"model","other.test")).isInstanceOf(IllegalStateException.class);
        }
        verifyNoInteractions(ledger);
    }
    @Test void completeReceiptSettlesOnceAndMissingReceiptHoldsAmount(){
        try(var scope=RecommendationPreferenceContext.open("owner","journey","request");var a=accounting.begin(ProviderCostAccounting.Capability.CHAT,"model","api.test")){
            a.submitted();a.jsonReceipt(200,"{\"id\":\"receipt\",\"model\":\"model\",\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":20}}");
        }
        verify(ledger).reported(eq(ticket),eq(new BigDecimal("0.000050")),eq(10L),eq(20L),anyLong(),eq("receipt"));verify(ledger,never()).unknown(any(),anyLong());
        reset(ledger);setup();
        try(var scope=RecommendationPreferenceContext.open("owner","journey","request");var a=accounting.begin(ProviderCostAccounting.Capability.CHAT,"model","api.test")){
            a.submitted();a.jsonReceipt(200,"{\"id\":\"receipt\",\"model\":\"model\",\"usage\":{\"prompt_tokens\":10}}");
        }
        verify(ledger).unknown(eq(ticket),anyLong());verify(ledger,never()).reported(any(),any(),anyLong(),anyLong(),anyLong(),anyString());
    }
    @Test void transportReservesBeforeDispatchAndPreservesBody()throws Exception {
        var request=mock(ClientHttpRequest.class);when(request.getURI()).thenReturn(URI.create("https://api.test/v1/chat/completions"));when(request.getMethod()).thenReturn(HttpMethod.POST);
        var execute=mock(ClientHttpRequestExecution.class);
        String receipt="{\"id\":\"receipt\",\"model\":\"model\",\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":20}}";
        when(execute.execute(any(),any())).thenReturn(new MockClientHttpResponse(receipt.getBytes(StandardCharsets.UTF_8),HttpStatus.OK));
        try(var scope=RecommendationPreferenceContext.open("owner","journey","request");var response=new ProviderCostHttpInterceptor(accounting,new ObjectMapper()).intercept(request,"{\"model\":\"model\"}".getBytes(StandardCharsets.UTF_8),execute)){
            assertThat(new String(response.getBody().readAllBytes(),StandardCharsets.UTF_8)).isEqualTo(receipt);
        }
        var order=inOrder(ledger,execute);order.verify(ledger).reserve(anyString(),anyString(),anyString(),eq("CHAT"),anyString(),anyString(),any(),any(),anyString(),matches("[a-f0-9]{64}"));
        order.verify(ledger).submitted(ticket);order.verify(execute).execute(any(),any());
    }
    @Test void exhaustedBudgetNeverDispatches()throws Exception {
        when(ledger.reserve(anyString(),anyString(),anyString(),anyString(),anyString(),anyString(),any(),any(),anyString(),anyString())).thenThrow(new IllegalStateException("budget"));
        var request=mock(ClientHttpRequest.class);when(request.getURI()).thenReturn(URI.create("https://api.test/v1/chat/completions"));when(request.getMethod()).thenReturn(HttpMethod.POST);
        var execute=mock(ClientHttpRequestExecution.class);
        try(var scope=RecommendationPreferenceContext.open("owner","journey","request")){
            assertThatThrownBy(()->new ProviderCostHttpInterceptor(accounting,new ObjectMapper()).intercept(request,"{\"model\":\"model\"}".getBytes(),execute)).isInstanceOf(IllegalStateException.class);
        }
        verifyNoInteractions(execute);
    }
    @Test void signedUrlRotationKeepsLogicalReferenceIdentity(){
        assertThat(ProviderCostAccounting.referenceIdentity("https://oss.test/image/version?signature=old"))
            .isEqualTo(ProviderCostAccounting.referenceIdentity("https://oss.test/image/version?signature=new"));
    }
    @Test void simulationCannotCallExternalProviderOrRunInProduction(){
        env.withProperty("app.ai.cost-ledger.pricing-mode","SIMULATED");
        try(var scope=RecommendationPreferenceContext.open("owner","journey","request")) {
            assertThatThrownBy(()->accounting.begin(ProviderCostAccounting.Capability.CHAT,"model","api.test"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Simulated");
            env.withProperty("app.ai.cost-ledger.profiles.chat.host","localhost");env.setActiveProfiles("prod");
            assertThatThrownBy(()->accounting.begin(ProviderCostAccounting.Capability.CHAT,"model","localhost"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Simulated");
        }
        verifyNoInteractions(ledger);
    }
    @Test void unsupportedCachedTariffRetainsReservationRatherThanInventingCost(){
        try(var scope=RecommendationPreferenceContext.open("owner","journey","request");
            var a=accounting.begin(ProviderCostAccounting.Capability.CHAT,"model","api.test")) {
            a.submitted();a.jsonReceipt(200,"{\"id\":\"receipt\",\"model\":\"model\",\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":20,\"prompt_tokens_details\":{\"cached_tokens\":5}}}");
        }
        verify(ledger).unknown(eq(ticket),anyLong());
        verify(ledger,never()).reported(any(),any(),anyLong(),anyLong(),anyLong(),anyString());
    }
    @Test void ttsUsesSupplierCharacterCountAndReceiptRatherThanInputTextLength(){
        String p="app.ai.cost-ledger.profiles.tts.";
        env.withProperty(p+"model","tts-model").withProperty(p+"host","api.test")
            .withProperty(p+"pricing-source","fixture-only").withProperty(p+"attempt-ceiling","1")
            .withProperty(p+"billing","CHARACTERS").withProperty(p+"unit-price","0.1")
            .withProperty(p+"billing-unit-characters","1000");
        try(var scope=RecommendationPreferenceContext.open("owner","journey","request");
            var a=accounting.begin(ProviderCostAccounting.Capability.TTS,"tts-model","api.test")) {
            a.submitted();a.jsonReceipt(200,"{\"request_id\":\"receipt\",\"usage\":{\"characters\":1500}}");
        }
        verify(ledger).reported(eq(ticket),eq(new BigDecimal("0.150000")),eq(0L),eq(0L),anyLong(),eq("receipt"));
    }
}
