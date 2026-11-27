package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.time.Duration;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ColorContractRecoveryTest {
    @Test void colorRepairIncludesFrozenKnownShadeWithoutChangingTheOriginalQuery()throws Exception{
        var sample=new StructuredContractRepairMatrixTest();
        var root=(ObjectNode)json.valueToTree(sample.sample(json.valueToTree(JsonOutputContract.GUIDE_ACTION.schema())));
        ((ObjectNode)root.path("query")).put("category","PANTS").put("color","MINT_GREEN");
        var invalid=color("FAMILY","MINT_GREEN").put("interpretationFamily","GREEN");
        invalid.withArray("interpretedAlternatives").add("LIGHT_GREEN");root.set("colors",patch(invalid).path("colors"));
        var draft=ColorPlanRepair.draft(JsonOutputContract.GUIDE_ACTION,root,json).orElseThrow();
        var input=json.readTree(ColorPlanRepair.data(draft,"薄荷绿裤子",json));
        assertThat(input.path("frozenQuery").path("color").asText()).isEqualTo("MINT_GREEN");
        assertThat(ColorPlanRepair.system()).contains("保留这个value","普通PREFERRED由后端处理近色补充");
        var fixed=ColorPlanRepair.merge(draft,patch(color("SHADE","MINT_GREEN")),json);
        assertThat(fixed.path("query")).isEqualTo(root.path("query"));
        assertThat(fixed.path("colors").get(0).path("value").asText()).isEqualTo("MINT_GREEN");
    }
    @TestFactory Stream<DynamicTest> everyKnownFineShadeRetainsItsCodeWhenMistypedAsAFamily(){
        return FashionColorTaxonomy.shades().keySet().stream().filter(v->!ColorConditionSchema.families().contains(v)).map(v->DynamicTest.dynamicTest("known-shade-type/"+v,()->{
            var original=plan(color("FAMILY",v));var fixed=ColorPlanRepair.normalizeKnownShadeScope(JsonOutputContract.ROUTE,original,json).orElseThrow();
            var expected=original.deepCopy();((ObjectNode)expected.path("constraints").path("colors").get(0)).put("matchScope","SHADE");
            assertThat(fixed).isEqualTo(expected);assertThat(original.path("constraints").path("colors").get(0).path("matchScope").asText()).isEqualTo("FAMILY");
        }));
    }
    @Test void typeNormalizationNeverGuessesUnknownColorsBrightnessOrInterpretationCandidates(){
        for(String value:List.of("GREEN","UNLISTED_SHADE","LIGHT"))assertThat(ColorPlanRepair.normalizeKnownShadeScope(JsonOutputContract.ROUTE,plan(color("FAMILY",value)),json)).isEmpty();
        assertThat(ColorPlanRepair.normalizeKnownShadeScope(JsonOutputContract.ROUTE,plan(color("TONE","LIGHT_GRAY")),json)).isEmpty();
        var interpreted=color("FAMILY","MINT_GREEN");interpreted.withArray("interpretedAlternatives").add("LIGHT_GREEN");
        assertThat(ColorPlanRepair.normalizeKnownShadeScope(JsonOutputContract.ROUTE,plan(interpreted),json)).isEmpty();
    }
    @Test void guideKnownShadeTypeDoesNotSpendModelRepairBudgetOrBroadenTheRequestedColor(){
        var sample=new StructuredContractRepairMatrixTest();var root=json.valueToTree(sample.sample(json.valueToTree(JsonOutputContract.GUIDE_ACTION.schema())));((ObjectNode)root).set("colors",patch(color("FAMILY","MINT_GREEN")).path("colors"));
        var model=mock(ChatModel.class);when(model.call(any(Prompt.class))).thenReturn(response(root));var planner=new LlmToolRoutePlanner(model,json,Duration.ofSeconds(2));
        try(var budget=AgentExecutionBudgetHolder.open(new AgentExecutionBudget(8,8))){
            var result=planner.proposeGuideJson(JsonOutputContract.GUIDE_ACTION,"理解请求","薄荷绿裤子").orElseThrow();
            assertThat(result.path("query")).isEqualTo(root.path("query"));assertThat(result.path("colors").get(0).path("value").asText()).isEqualTo("MINT_GREEN");assertThat(result.path("colors").get(0).path("matchScope").asText()).isEqualTo("SHADE");
            assertThat(AgentExecutionBudgetHolder.current().orElseThrow().correctionsUsed()).isZero();verify(model).call(any(Prompt.class));
        }finally{planner.shutdown();}
    }
    final ObjectMapper json=new ObjectMapper();
    ObjectNode color(String scope,String value){
        var n=json.createObjectNode().put("category","PANTS").put("value",value).put("matchScope",scope).put("operation","INCLUDE").put("strength","HARD").put("coverage","PRIMARY").put("lifetime","TARGET").put("evidence","浅色裤子").put("requirement","PREFERRED").put("relatedPenalty",true).put("interpretationFamily","").put("anyOfGroup","");n.putArray("interpretedAlternatives");return n;
    }
    ObjectNode patch(JsonNode... colors){var p=json.createObjectNode();var a=p.putArray("colors");for(var c:colors)a.add(c);return p;}
    ObjectNode plan(ObjectNode c){
        var n=RecoveryGatewayCapabilityTest.plan(RecoveryGatewayCapabilityTest.SEARCH,false);n.withObject("constraints").set("colors",patch(c).path("colors"));
        n.withObject("constraints").putArray("preserved").addObject().put("role","TOP").put("origin","QUOTED").put("id","quoted:0").put("evidence","保留这件上衣");return n;
    }
    ChatResponse response(JsonNode n){return new ChatResponse(List.of(new Generation(new AssistantMessage(n.toString()))));}
    @TestFactory Stream<DynamicTest> everyPaletteShadeAndFamilyUsesItsOwnContract(){
        return Stream.concat(FashionColorTaxonomy.shades().keySet().stream().map(v->DynamicTest.dynamicTest("shade/"+v,()->assertThat(JsonOutputContract.COLOR_CONDITION_REPAIR.matches(patch(color("SHADE",v)),json)).isTrue())),ColorConditionSchema.families().stream().map(v->DynamicTest.dynamicTest("family/"+v,()->assertThat(JsonOutputContract.COLOR_CONDITION_REPAIR.matches(patch(color("FAMILY",v)),json)).isTrue())));
    }
    @TestFactory Stream<DynamicTest> toneNeverAcceptsAShadeValue(){return FashionColorTaxonomy.shades().keySet().stream().map(v->DynamicTest.dynamicTest("invalid-tone/"+v,()->{
        var c=color("TONE",v);assertThat(JsonOutputContract.COLOR_CONDITION_REPAIR.matches(patch(c),json)).isFalse();
        assertThatThrownBy(()->PlannedColorPolicy.read(patch(c).path("colors"),json)).hasMessageContaining("TONE");
    }));}
    @Test void validBrightnessDoesNotNeedHueInterpretations(){for(String value:List.of("LIGHT","DARK")){
        var p=patch(color("TONE",value));assertThat(JsonOutputContract.COLOR_CONDITION_REPAIR.matches(p,json)).isTrue();assertThat(PlannedColorPolicy.read(p.path("colors"),json).getFirst().value()).isEqualTo(value);
    }}
    @Test void tonesRejectHueAlternativesAndHueFamilies(){
        var c=color("TONE","LIGHT");c.withArray("interpretedAlternatives").add("LIGHT_GRAY");assertThat(JsonOutputContract.COLOR_CONDITION_REPAIR.matches(patch(c),json)).isFalse();
        c.withArray("interpretedAlternatives").removeAll();c.put("interpretationFamily","GRAY");assertThat(JsonOutputContract.COLOR_CONDITION_REPAIR.matches(patch(c),json)).isFalse();
    }
    @Test void sharedSchemaAndReaderEnforceTheSameCandidateLimit(){
        var c=color("SHADE","LIGHT_BLUE");c.put("interpretationFamily","BLUE");c.withArray("interpretedAlternatives").add("LIGHT_BLUE").add("BLUE").add("NAVY");
        assertThat(JsonOutputContract.COLOR_CONDITION_REPAIR.matches(patch(c),json)).isTrue();assertThat(PlannedColorPolicy.read(patch(c).path("colors"),json)).hasSize(1);
        c.withArray("interpretedAlternatives").add("ROYAL_BLUE");assertThat(JsonOutputContract.COLOR_CONDITION_REPAIR.matches(patch(c),json)).isFalse();assertThat(JsonOutputContract.COLOR_CONDITION_REPAIR.problem(patch(c),json)).contains("at most 3");assertThatThrownBy(()->PlannedColorPolicy.read(patch(c).path("colors"),json)).hasMessageContaining("three");
    }
    @Test void sharedSchemaRejectsAShadeAsAParentFamily(){assertThat(JsonOutputContract.COLOR_CONDITION_REPAIR.matches(patch(color("FAMILY","LIGHT_GRAY")),json)).isFalse();}
    @Test void repairFeedbackIncludesAllTheIndependentColorCombinationErrors(){
        var c=color("FAMILY","LIGHT_GRAY").put("interpretationFamily","LIGHT");c.withArray("interpretedAlternatives").add("LIGHT_GRAY").add("LIGHT_BLUE").add("LIGHT_KHAKI").add("OFF_WHITE");
        assertThat(JsonOutputContract.COLOR_CONDITION_REPAIR.problems(patch(c),json)).hasSize(3).anyMatch(s->s.contains("value")).anyMatch(s->s.contains("at most 3")).anyMatch(s->s.contains("interpretationFamily"));
    }
    @Test void invalidLockedFieldsUseStructuralRepairRatherThanAColorOnlyLoop(){
        assertThat(ColorPlanRepair.draft(JsonOutputContract.ROUTE,plan(color("TONE","LIGHT_GRAY").put("operation","MADE_UP")),json)).isEmpty();
    }
    @Test void explicitEitherBranchesStaySeparateFromInterpretationCandidates(){
        var a=color("SHADE","BLACK").put("anyOfGroup","PANTS_COLOR");var b=color("TONE","LIGHT").put("anyOfGroup","PANTS_COLOR");
        assertThat(JsonOutputContract.COLOR_CONDITION_REPAIR.matches(patch(a,b),json)).isTrue();var policy=new EffectiveColorPolicy(PlannedColorPolicy.read(patch(a,b).path("colors"),json));assertThat(policy.constraints()).hasSize(2);
    }
    @Test void correctingToneCannotChangeThePreservedGarmentOrOtherPlanFields(){
        var original=plan(color("TONE","LIGHT_GRAY"));var draft=ColorPlanRepair.draft(JsonOutputContract.ROUTE,original,json).orElseThrow();var fixed=ColorPlanRepair.merge(draft,patch(color("TONE","LIGHT")),json);
        var before=original.deepCopy();before.withObject("constraints").remove("colors");var after=fixed.deepCopy();((ObjectNode)after.path("constraints")).remove("colors");assertThat(after).isEqualTo(before);
        assertThat(original.path("constraints").path("colors").get(0).path("value").asText()).isEqualTo("LIGHT_GRAY");
    }
    @Test void repairCannotDropAConditionChangeAnOrGroupOrRelaxExclusion(){
        var first=color("TONE","LIGHT_GRAY").put("anyOfGroup","PANTS_COLOR");var exclusion=color("SHADE","BLACK").put("operation","EXCLUDE").put("requirement","REQUIRED");var original=plan(first);original.withObject("constraints").withArray("colors").add(exclusion);
        var draft=ColorPlanRepair.draft(JsonOutputContract.ROUTE,original,json).orElseThrow();
        assertThatThrownBy(()->ColorPlanRepair.merge(draft,patch(color("TONE","LIGHT")),json)).hasMessageContaining("COUNT");
        var light=color("TONE","LIGHT").put("anyOfGroup","PANTS_COLOR");var bad=exclusion.deepCopy().put("strength","SOFT");assertThatThrownBy(()->ColorPlanRepair.merge(draft,patch(light,bad),json)).hasMessageContaining("PROTECTED_FIELD");
        assertThatThrownBy(()->ColorPlanRepair.merge(draft,patch(light.deepCopy().put("anyOfGroup",""),exclusion),json)).hasMessageContaining("PROTECTED_FIELD");
    }
    @Test void routeRepairUsesTheOriginalDraftAndRejectsANewRequest(){
        var model=mock(ChatModel.class);when(model.call(any(Prompt.class))).thenReturn(response(plan(color("TONE","LIGHT_GRAY"))),response(patch(color("TONE","LIGHT"))));
        var cb=mock(ToolCallback.class);when(cb.getToolDefinition()).thenReturn(ToolDefinition.builder().name(RecoveryGatewayCapabilityTest.SEARCH).description("query").inputSchema("{}").build());
        var planner=new LlmToolRoutePlanner(model,json,Duration.ofSeconds(2));try(var budget=AgentExecutionBudgetHolder.open(new AgentExecutionBudget(8,8))){
            assertThat(planner.plan("保留这件上衣，浅色裤子",List.of(),List.of(cb),0)).isEmpty();assertThat(planner.hasColorRepair()).isTrue();assertThat(planner.repairLastColors("别的用户请求",List.of(cb))).isEmpty();
            var repaired=planner.repairLastColors("保留这件上衣，浅色裤子",List.of(cb)).orElseThrow();assertThat(repaired.constraints().colors()).singleElement().satisfies(c->assertThat(c.value()).isEqualTo("LIGHT"));assertThat(repaired.constraints().preserved().getFirst().id()).isEqualTo("quoted:0");verify(model,times(2)).call(any(Prompt.class));
        }finally{planner.shutdown();}
    }
    @Test void guideUsesTheSameColorOnlyRepairWithoutReplacingItsQuery(){
        var sample=new StructuredContractRepairMatrixTest();var root=json.valueToTree(sample.sample(json.valueToTree(JsonOutputContract.GUIDE_ACTION.schema())));((ObjectNode)root).set("colors",patch(color("TONE","LIGHT_GRAY")).path("colors"));
        var model=mock(ChatModel.class);when(model.call(any(Prompt.class))).thenReturn(response(root),response(patch(color("TONE","LIGHT"))));var planner=new LlmToolRoutePlanner(model,json,Duration.ofSeconds(2));
        try(var budget=AgentExecutionBudgetHolder.open(new AgentExecutionBudget(8,8))){var result=planner.proposeGuideJson(JsonOutputContract.GUIDE_ACTION,"理解请求","浅色裤子").orElseThrow();assertThat(result.path("query")).isEqualTo(root.path("query"));assertThat(result.path("colors").get(0).path("value").asText()).isEqualTo("LIGHT");assertThat(AgentExecutionBudgetHolder.current().orElseThrow().correctionsUsed()).isEqualTo(1);}finally{planner.shutdown();}
    }
}
