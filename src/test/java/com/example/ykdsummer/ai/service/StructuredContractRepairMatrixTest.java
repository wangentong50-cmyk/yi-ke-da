package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.*;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import java.util.stream.Stream;
import java.time.Duration;
import org.junit.jupiter.api.*;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import static org.mockito.Mockito.*;
import static org.assertj.core.api.Assertions.*;

class StructuredContractRepairMatrixTest {
    @Test void seenAuthorizationHasTypedFieldsWhileLegacyGuidePayloadsStillValidate(){
        var value=(com.fasterxml.jackson.databind.node.ObjectNode)json.valueToTree(sample(json.valueToTree(JsonOutputContract.GUIDE_ACTION.schema())));
        value.remove(List.of("includeSeen","includeSeenEvidence"));assertThat(JsonOutputContract.GUIDE_ACTION.matches(value,json)).isTrue();
        value.put("includeSeen",true).put("includeSeenEvidence","允许看过的款式");assertThat(JsonOutputContract.GUIDE_ACTION.matches(value,json)).isTrue();
        value.put("includeSeen","true");assertThat(JsonOutputContract.GUIDE_ACTION.matches(value,json)).isFalse();
    }
    @Test void filterReviewAcceptsTheActualAggregateShapeFieldButRejectsUnknownFields()throws Exception{
        var value=json.readTree("{\"allowed\":true,\"problem\":\"\",\"updateMode\":\"NEW_TARGET\",\"changedFields\":[\"shape\",\"color\"],\"clearedFields\":[\"shape\"]}");
        assertThat(JsonOutputContract.FILTER_VERIFY.matches(value,json)).isTrue();
        ((com.fasterxml.jackson.databind.node.ObjectNode)value).putArray("changedFields").add("accountOwner");
        assertThat(JsonOutputContract.FILTER_VERIFY.matches(value,json)).isFalse();
    }
    final ObjectMapper json=new ObjectMapper();
    ChatResponse response(String text) { return new ChatResponse(List.of(new Generation(new AssistantMessage(text),ChatGenerationMetadata.builder().finishReason("stop").build()))); }
    Object sample(JsonNode schema) {
        if(schema.has("enum")){var value=schema.path("enum").get(0);return value.isIntegralNumber()?value.intValue():value.asText();}
        return switch(schema.path("type").asText()) {
            case "object" -> {var result=new LinkedHashMap<String,Object>();schema.path("properties").fields().forEachRemaining(e->result.put(e.getKey(),sample(e.getValue())));yield result;}
            case "array" -> List.of();case "boolean" -> false;case "integer" -> 1;case "number" -> .8;default -> "";
        };
    }
    @TestFactory Stream<DynamicTest> everyClosedContractRepairsOnlyItsOwnJson() {
        return Arrays.stream(JsonOutputContract.values()).filter(c->c!=JsonOutputContract.ROUTE&&(c.supportsStrictSchema()||c==JsonOutputContract.GUIDE_ACTION||c==JsonOutputContract.PHOTO_REQUIREMENTS))
                .flatMap(contract->Stream.of("{}","not-json","[]").map(invalid->DynamicTest.dynamicTest(contract+"/"+invalid,()->{
                    var model=mock(ChatModel.class);var valid=json.writeValueAsString(sample(json.valueToTree(contract.schema())));
                    when(model.call(any(Prompt.class))).thenReturn(response(invalid),response(valid));
                    var planner=new LlmToolRoutePlanner(model,json,Duration.ofSeconds(2));
                    try(var budget=AgentExecutionBudgetHolder.open(new AgentExecutionBudget(8,4))) {
                        assertThat(planner.proposeGuideJson(contract,"审核原始条件","{\"raw\":\"白色上衣配深色裤子\"}")).isPresent();
                        var calls=org.mockito.ArgumentCaptor.forClass(Prompt.class);verify(model,times(2)).call(calls.capture());
                        assertThat(calls.getAllValues().getLast().getSystemMessage().getText()).contains("完整JSON Schema");
                        assertThat(AgentExecutionBudgetHolder.current().orElseThrow().correctionsUsed()).isEqualTo(1);
                    }finally{planner.shutdown();}
                })));
    }
    @Test void noBudgetNeverAttemptsAnExtraRepair() {
        var model=mock(ChatModel.class);when(model.call(any(Prompt.class))).thenReturn(response("{}"));
        var planner=new LlmToolRoutePlanner(model,json,Duration.ofSeconds(2));
        try(var budget=AgentExecutionBudgetHolder.open(new AgentExecutionBudget(1,1))) {
            assertThat(planner.proposeGuideJson(JsonOutputContract.PLAN_FILTER_VERIFY,"审核","{}")).isEmpty();
            verify(model,times(1)).call(any(Prompt.class));
        }finally{planner.shutdown();}
    }
    @Test void aNewGuideCorrectionCanRepairTheSameColorWithoutResettingGlobalLimits()throws Exception {
        var helper=new ColorContractRecoveryTest();
        var draft=(com.fasterxml.jackson.databind.node.ObjectNode)json.valueToTree(sample(json.valueToTree(JsonOutputContract.GUIDE_ACTION.schema())));
        draft.set("colors",helper.patch(helper.color("TONE","DENIM_BLUE")).path("colors"));
        var invalidPatch=helper.patch(helper.color("FAMILY","BLUE").put("anyOfGroup","CHANGED_GROUP"));
        var validPatch=helper.patch(helper.color("FAMILY","BLUE"));
        var model=mock(ChatModel.class);when(model.call(any(Prompt.class))).thenReturn(response(draft.toString()),response(invalidPatch.toString()),response(draft.toString()),response(validPatch.toString()));
        var planner=new LlmToolRoutePlanner(model,json,Duration.ofSeconds(2));var quota=new AgentExecutionBudget(8,4);
        try(var budget=AgentExecutionBudgetHolder.open(quota)) {
            assertThat(planner.proposeGuideJson(JsonOutputContract.GUIDE_ACTION,"initial guide","same data")).isEmpty();
            assertThat(planner.lastRejection()).contains("PROTECTED_FIELD");
            assertThat(AgentRecovery.reserve("GUIDE","INVALID_STRUCTURE",planner.lastRejection(),false)).isTrue();
            var result=planner.proposeGuideJson(JsonOutputContract.GUIDE_ACTION,"initial guide: fix protected fields","same data").orElseThrow();
            assertThat(result.path("colors").get(0).path("value").asText()).isEqualTo("BLUE");
            assertThat(result.path("colors").get(0).path("anyOfGroup").asText()).isEmpty();
            assertThat(quota.correctionsUsed()).isEqualTo(3);
            assertThat(quota.replansUsed()).isZero();
            assertThat(AgentRecovery.reserve("GUIDE","ANOTHER_CORRECTION","next",false)).isFalse();
            verify(model,times(4)).call(any(Prompt.class));
        }finally{planner.shutdown();}
    }
    @Test void anUnchangedGuideFailureCannotRepeatItsColorCorrection()throws Exception {
        var helper=new ColorContractRecoveryTest();var draft=(com.fasterxml.jackson.databind.node.ObjectNode)json.valueToTree(sample(json.valueToTree(JsonOutputContract.GUIDE_ACTION.schema())));
        draft.set("colors",helper.patch(helper.color("TONE","DENIM_BLUE")).path("colors"));
        var invalid=helper.patch(helper.color("FAMILY","BLUE").put("anyOfGroup","CHANGED_GROUP"));
        var model=mock(ChatModel.class);when(model.call(any(Prompt.class))).thenReturn(response(draft.toString()),response(invalid.toString()),response(draft.toString()));
        var planner=new LlmToolRoutePlanner(model,json,Duration.ofSeconds(2));var quota=new AgentExecutionBudget(8,4);
        try(var budget=AgentExecutionBudgetHolder.open(quota)) {
            assertThat(planner.proposeGuideJson(JsonOutputContract.GUIDE_ACTION,"same guide","same data")).isEmpty();
            assertThat(planner.proposeGuideJson(JsonOutputContract.GUIDE_ACTION,"same guide","same data")).isEmpty();
            assertThat(quota.correctionsUsed()).isEqualTo(1);verify(model,times(3)).call(any(Prompt.class));
        }finally{planner.shutdown();}
    }
    @Test void planAndQueryContractsHaveDifferentAllowedNames() {
        var result=json.createObjectNode().put("allowed",true).put("problem","").put("updateMode","NEW_TARGET");
        result.putArray("changedFields").add("garments").add("soft");result.putArray("clearedFields");
        assertThat(JsonOutputContract.PLAN_FILTER_VERIFY.matches(result,json)).isTrue();
        assertThat(JsonOutputContract.FILTER_VERIFY.problem(result,json)).contains("unsupported");
        result.withArray("changedFields").removeAll().add("shape.LENGTH");
        assertThat(JsonOutputContract.FILTER_VERIFY.matches(result,json)).isTrue();
        assertThat(JsonOutputContract.PLAN_FILTER_VERIFY.problem(result,json)).contains("unsupported");
    }
}
