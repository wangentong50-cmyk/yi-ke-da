package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.ProviderCostTransportConfiguration;
import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.web.client.RestClientAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.test.web.client.MockRestServiceServer;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ProviderCostTransportConfigurationTest {
    @Test void bootProvidedTransportAccountsEveryActualRequestAndPreservesReceipt() {
        var ledger=mock(AiCostLedger.class);
        var ticket=new AiCostLedger.Ticket("id","owner","journey",BigDecimal.ONE,"SIM_CNY");
        when(ledger.reserve(anyString(),anyString(),anyString(),anyString(),anyString(),anyString(),any(),any(),anyString(),anyString())).thenReturn(ticket);
        when(ledger.reported(any(),any(),anyLong(),anyLong(),anyLong(),anyString())).thenReturn(true);
        var env=new MockEnvironment().withProperty("app.ai.cost-ledger.currency","SIM_CNY")
            .withProperty("app.ai.cost-ledger.journey-limit","20")
            .withProperty("app.ai.cost-ledger.pricing-mode","SIMULATED");
        String prefix="app.ai.cost-ledger.profiles.chat.";
        env.withProperty(prefix+"model","fixture-chat").withProperty(prefix+"host","localhost")
            .withProperty(prefix+"attempt-ceiling","1").withProperty(prefix+"pricing-source","fixture-only")
            .withProperty(prefix+"billing","TOKENS").withProperty(prefix+"input-price-per-million","1")
            .withProperty(prefix+"output-price-per-million","2");
        var json=new ObjectMapper();var accounting=new ProviderCostAccounting(ledger,env,json);
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(RestClientAutoConfiguration.class))
            .withUserConfiguration(ProviderCostTransportConfiguration.class)
            .withPropertyValues("app.ai.cost-ledger.enabled=true","app.ai.cost-ledger.transport-enabled=true")
            .withBean(ProviderCostAccounting.class,()->accounting).withBean(ObjectMapper.class,()->json)
            .run(context->{
                assertThat(context).hasNotFailed();
                var builder=context.getBean(RestClient.Builder.class);
                var server=MockRestServiceServer.bindTo(builder).build();
                String response="{\"id\":\"fixture-receipt\",\"model\":\"fixture-chat\",\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":20}}";
                for(int i=0;i<2;i++)server.expect(requestTo("http://localhost/v1/chat/completions"))
                    .andRespond(withSuccess(response,MediaType.APPLICATION_JSON));
                var client=builder.build();
                try(var scope=RecommendationPreferenceContext.open("owner","journey","request")) {
                    for(int i=0;i<2;i++)assertThat(client.post().uri("http://localhost/v1/chat/completions")
                        .contentType(MediaType.APPLICATION_JSON).body("{\"model\":\"fixture-chat\"}")
                        .retrieve().body(String.class)).isEqualTo(response);
                }
                server.verify();
            });
        verify(ledger,times(2)).reserve(anyString(),anyString(),anyString(),eq("CHAT"),anyString(),anyString(),any(),any(),anyString(),matches("[a-f0-9]{64}"));
        verify(ledger,times(2)).submitted(ticket);
        verify(ledger,times(2)).reported(eq(ticket),eq(new BigDecimal("0.000050")),eq(10L),eq(20L),anyLong(),eq("fixture-receipt"));
    }
}
