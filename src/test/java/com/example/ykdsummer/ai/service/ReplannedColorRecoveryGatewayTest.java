package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.storefront.StorefrontGarmentTaskStore;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ReplannedColorRecoveryGatewayTest {
    @ParameterizedTest @ValueSource(booleans={false,true})
    void sourceReplanCannotBypassColorRepairOrRefreshTheRequestBudget(boolean stuck)throws Exception{
        var helper=new ColorContractRecoveryTest();var valid=helper.color("TONE","LIGHT");var broken=helper.color("TONE","LIGHT_GRAY");
        var original=RecoveryGatewayCapabilityTest.plan(RecoveryGatewayCapabilityTest.SEARCH,false);original.withObject("constraints").withArray("colors").add(broken);
        var correct=original.path("constraints").path("colors").deepCopy();((ArrayNode)correct).set(1,valid);
        try(var probe=new RecoveryGatewayCapabilityTest.Probe("source-replan-color",false)) {
            var tasks=mock(StorefrontGarmentTaskStore.class);when(tasks.problem(any())).thenReturn("衣物任务：SOURCE_CONFLICT_TEST","");ReflectionTestUtils.setField(probe.gateway,"garmentTasks",tasks);
            var calls=new AtomicInteger();probe.server.removeContext("/chat/completions");probe.server.createContext("/chat/completions",exchange->{try{
                var input=RecoveryGatewayCapabilityTest.JSON.readTree(exchange.getRequestBody().readAllBytes());String output;
                if(input.path("tools").isEmpty()){
                    int n=calls.incrementAndGet();if(n==1||n==3)output=original.toString();else{var patch=RecoveryGatewayCapabilityTest.JSON.createObjectNode();patch.set("colors",stuck&&n>=4?original.path("constraints").path("colors"):correct);output=patch.toString();}
                    output=RecoveryGatewayCapabilityTest.response(output,null);
                }else output=RecoveryGatewayCapabilityTest.response("",RecoveryGatewayCapabilityTest.toolCall(RecoveryGatewayCapabilityTest.SEARCH,RecoveryGatewayCapabilityTest.goodArgs()));
                byte[] bytes=output.getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().add("Content-Type","application/json");exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);
            }finally{exchange.close();}});
            try(var quota=AgentExecutionBudgetHolder.open(probe.budget);var owner=RecommendationPreferenceContext.open("isolated-color-probe","journey","request");var outcome=AgentGuideTurnOutcome.open();var facts=VisualRecommendationContext.open(new VisualRecommendationContext.State(Set.of(),g->true,"",new VisualRecommendationContext.Facts(Map.of("category","PANTS","shape",Map.of("LENGTH","FULL_LENGTH")),null,false)))) {
                probe.gateway.generate("isolated-color-probe",List.of(),RecoveryGatewayCapabilityTest.RAW+"换一条浅色裤子。");
                assertThat(calls.get()).isEqualTo(4);assertThat(probe.budget.correctionsUsed()).isEqualTo(3);assertThat(probe.budget.replansUsed()).isEqualTo(1);
                if(stuck){assertThat(probe.executed).isEmpty();assertThat(outcome.planningFailed()).isTrue();}
                else{assertThat(probe.executed).hasSize(1);assertThat(outcome.planningFailed()).isFalse();verify(tasks,times(2)).problem(any());}
            }
        }
    }
}
