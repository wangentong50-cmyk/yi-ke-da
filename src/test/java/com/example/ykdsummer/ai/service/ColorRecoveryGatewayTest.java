package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.fashion.application.*;
import com.fasterxml.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

/** Exercises the real production gateway and Spring AI tool loop after injected bad model outputs. */
class ColorRecoveryGatewayTest {
    @ParameterizedTest @ValueSource(strings={"repair-once","repair-twice","stuck"})
    void actualGatewayRepairsOrStopsWithinOneSharedBudget(String fault)throws Exception{
        var helper=new ColorContractRecoveryTest();var valid=helper.color("TONE","LIGHT");var broken=helper.color("TONE","LIGHT_GRAY");var original=RecoveryGatewayCapabilityTest.plan(RecoveryGatewayCapabilityTest.SEARCH,false);original.withObject("constraints").withArray("colors").add(broken);
        var correct=original.path("constraints").path("colors").deepCopy();((ArrayNode)correct).set(1,valid);var tooMany=valid.deepCopy().put("value","LIGHT_GRAY").put("matchScope","FAMILY");tooMany.withArray("interpretedAlternatives").add("LIGHT_GRAY").add("LIGHT_BLUE").add("LIGHT_KHAKI").add("OFF_WHITE");
        try(var probe=new RecoveryGatewayCapabilityTest.Probe("color-contract",false)){
            var routes=new AtomicInteger();probe.server.removeContext("/chat/completions");probe.server.createContext("/chat/completions",exchange->{try{
                var input=RecoveryGatewayCapabilityTest.JSON.readTree(exchange.getRequestBody().readAllBytes());String output;
                if(input.path("tools").isEmpty()){
                    int call=routes.incrementAndGet();if(call==1)output=original.toString();else{var patch=RecoveryGatewayCapabilityTest.JSON.createObjectNode();var colors=correct.deepCopy();if(fault.equals("stuck")||fault.equals("repair-twice")&&call==2)((ArrayNode)colors).set(1,tooMany);patch.set("colors",colors);output=patch.toString();}
                    output=RecoveryGatewayCapabilityTest.response(output,null);
                }else output=RecoveryGatewayCapabilityTest.response("",RecoveryGatewayCapabilityTest.toolCall(RecoveryGatewayCapabilityTest.SEARCH,RecoveryGatewayCapabilityTest.goodArgs()));
                var bytes=output.getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().add("Content-Type","application/json");exchange.sendResponseHeaders(200,bytes.length);exchange.getResponseBody().write(bytes);
            }finally{exchange.close();}});
            var raw=RecoveryGatewayCapabilityTest.RAW+"换一条浅色裤子。";
            try(var quota=AgentExecutionBudgetHolder.open(probe.budget);var owner=RecommendationPreferenceContext.open("isolated-color-probe","journey","request");var outcome=AgentGuideTurnOutcome.open();var facts=VisualRecommendationContext.open(new VisualRecommendationContext.State(Set.of(),g->true,"",new VisualRecommendationContext.Facts(Map.of("category","PANTS","shape",Map.of("LENGTH","FULL_LENGTH")),null,false)))){
                var reply=probe.gateway.generate("isolated-color-probe",List.of(),raw);
                if(fault.equals("stuck")){assertThat(outcome.planningFailed()).isTrue();assertThat(probe.executed).isEmpty();assertThat(reply.protocol()).contains("fail-closed");}
                else{assertThat(probe.executed).hasSize(1);assertThat(outcome.planningFailed()).isFalse();assertThat(reply.text()).contains("TEST-PANTS-001");}
                assertThat(routes.get()).isEqualTo(fault.equals("repair-once")?2:3);assertThat(probe.budget.correctionsUsed()).isEqualTo(fault.equals("repair-once")?1:2);assertThat(probe.budget.replansUsed()).isZero();
            }
        }
    }
}
