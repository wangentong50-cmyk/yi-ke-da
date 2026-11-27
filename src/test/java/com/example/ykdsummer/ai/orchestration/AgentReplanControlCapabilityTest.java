package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.fashion.application.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

/** Exercises production control code, not a simulated success response. No model/API calls. */
class AgentReplanControlCapabilityTest {
    @Test void anImageReferenceOptionalLabelMayChangeButItsAssetVersionMustNot()throws Exception{
        var original=plan(List.of("get_current_weather")).withReferences(List.of(new LlmToolRoutePlanner.Reference("IMAGE_ASSET","","image",1)));
        try(var quota=AgentExecutionBudgetHolder.open(new AgentExecutionBudget(8,8));var control=AgentReplanControl.open(()->false)){
            control.bind(original);control.callback().call(request(control));assertThatThrownBy(control::throwIfPending).isInstanceOf(AgentReplanControl.Requested.class);
            assertThat(control.problem(original.withReferences(List.of(new LlmToolRoutePlanner.Reference("IMAGE_ASSET","image","image",1))))).isEmpty();
            assertThat(control.problem(original.withReferences(List.of(new LlmToolRoutePlanner.Reference("IMAGE_ASSET","image","image",2))))).isNotEmpty();
        }
    }
    @Test void verifiedTaskMayRecoverAfterDraftImagesButNeverAfterAPaidSubmission()throws Exception{
        var fixed=new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,"blue-top","blue","TOP","TOP","LIGHT_BLUE","public","blue",1);
        var conditions=new LlmToolRoutePlanner.Constraints("PANTS",Set.of(),Set.of(),List.of(),List.of(new com.example.ykdsummer.fashion.domain.FashionGarmentRequirement("BOTTOM","PANTS","裤子",List.of())),List.of(new com.example.ykdsummer.fashion.domain.FashionPreservedGarment("TOP","QUOTED","quoted:0","")));
        var task=new com.example.ykdsummer.fashion.domain.GarmentTaskContract("task",1,"user","journey","request",List.of(fixed),conditions);
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var context=GarmentTaskContext.open();var budget=AgentExecutionBudgetHolder.open(new AgentExecutionBudget(8,8));var control=AgentReplanControl.open(()->true)){
            GarmentTaskContext.bind(task);var original=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of("search_quoted_companions"),"","COMPANION_SEARCH","SEARCH_EXTERNAL_CANDIDATES",Set.of(),List.of(),"EXTERNAL_CANDIDATE","BOTTOM",conditions,List.of(),false,1);
            control.bind(original);assertThat(control.available()).isTrue();assertThat(control.callback().call(request(control))).contains("REPLAN_APPROVED");assertThatThrownBy(control::throwIfPending).isInstanceOf(AgentReplanControl.Requested.class);
            var corrected=new LlmToolRoutePlanner.Plan(original.decision(),original.selectedTools(),"",original.intent(),"MORE_OPTIONS",Set.of(),List.of(),original.source(),original.targetSlot(),conditions,List.of(),false,1);assertThat(control.problem(corrected)).isEmpty();
            var paid=new LlmToolRoutePlanner.Plan(original.decision(),List.of("try_on_quoted_outfit"),"","TRY_ON","TRY_ON",Set.of(),List.of(),original.source(),original.targetSlot(),conditions,List.of(),true,1);assertThat(control.problem(paid)).isNotEmpty();
        }
    }
    @Test void explicitToolCapabilityFeedbackConsumesOneReplanWithoutAnExtraParameterRepair(){
        var budget=new AgentExecutionBudget(8,8);
        try(var quota=AgentExecutionBudgetHolder.open(budget);var c=AgentReplanControl.open(()->false)){
            c.bind(plan(List.of("search_fashion_products")));
            assertThat(AgentReplanControl.requestFromToolFeedback("search_fashion_products","MISSING_CAPABILITY","需要先读取天气")).isTrue();
            assertThat(budget.correctionsUsed()).isEqualTo(1);assertThat(budget.replansUsed()).isEqualTo(1);
            assertThatThrownBy(c::throwIfPending).isInstanceOf(AgentReplanControl.Requested.class);
            assertThat(AgentReplanControl.requestFromToolFeedback("search_fashion_products","MISSING_CAPABILITY","再次申请")).isFalse();
        }
    }
    final ObjectMapper json=new ObjectMapper();
    @ParameterizedTest @ValueSource(strings={"compose_retained_outfit","compose_external_outfit_board","show_selected_outfit_board","generate_image","virtual_try_on_selected_outfit","compose_temporary_garment_outfit_board"})
    void localBoardImageFlagCanRecoverButNeverAuthorizesPaidGeneration(String tool)throws Exception{
        try(var quota=AgentExecutionBudgetHolder.open(new AgentExecutionBudget(8,8));var control=AgentReplanControl.open(()->false)){
            var original=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of("compose_external_outfit_board"),"","OUTFIT_BOARD","OUTFIT_BOARD",Set.of(),List.of(),"EXTERNAL_CANDIDATE","OUTFIT",LlmToolRoutePlanner.Constraints.empty(),List.of(),true,.99);
            control.bind(original);assertThat(control.callback().call(request(control))).contains("REPLAN_APPROVED");assertThatThrownBy(control::throwIfPending).isInstanceOf(AgentReplanControl.Requested.class);
            var revised=new LlmToolRoutePlanner.Plan(original.decision(),List.of(tool),"",original.intent(),original.action(),Set.of(),List.of(),original.source(),original.targetSlot(),original.constraints(),List.of(),true,.99);
            if(Set.of("compose_retained_outfit","compose_external_outfit_board","show_selected_outfit_board").contains(tool))assertThat(control.problem(revised)).isEmpty();
            else assertThat(control.problem(revised)).isNotEmpty();
        }
    }
    LlmToolRoutePlanner.Plan plan(List<String> tools){
        return new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,tools,"","SEARCH_EXTERNAL_PANTS","SEARCH_EXTERNAL_CANDIDATES",Set.of(),List.of(),"EXTERNAL_CANDIDATE","BOTTOM",new LlmToolRoutePlanner.Constraints("PANTS",Set.of("长裤"),Set.of()),List.of(),false,.99);
    }
    String request(AgentReplanControl control) throws Exception {
        String id=json.readTree(control.callback().getToolDefinition().inputSchema()).path("properties").path("planId").path("enum").get(0).asText();
        return json.writeValueAsString(Map.of("planId",id,"reasonCode","TOOL_SCOPE_MISMATCH","detail","当前只有天气工具，缺少检索长裤的能力"));
    }
    @Test void acceptedRequestReallyInterruptsExecutionAndAllowsOnlyOneNewReadOnlyPlan() throws Exception {
        var budget=new AgentExecutionBudget(8,8);
        try(var quota=AgentExecutionBudgetHolder.open(budget);var control=AgentReplanControl.open(()->false)){
            control.bind(plan(List.of("get_current_weather")));
            assertThat(control.available()).isTrue();
            assertThat(control.callback().call(request(control))).contains("REPLAN_APPROVED");
            assertThatThrownBy(control::throwIfPending).isInstanceOf(AgentReplanControl.Requested.class);
            assertThat(control.problem(plan(List.of("search_fashion_products")))).isEmpty();
            assertThat(control.available()).isFalse();
            assertThat(control.callback().call(request(control))).contains("REPLAN_BLOCKED");
            assertThat(budget.replansUsed()).isEqualTo(1);
        }
    }
    @ParameterizedTest @ValueSource(strings={"source","target","constraints","reference","write"})
    void replanCannotChangeConfirmedFactsOrAcquireWriteTools(String change) throws Exception {
        try(var quota=AgentExecutionBudgetHolder.open(new AgentExecutionBudget(8,8));var control=AgentReplanControl.open(()->false)){
            var original=plan(List.of("get_current_weather"));control.bind(original);
            control.callback().call(request(control));assertThatThrownBy(control::throwIfPending).isInstanceOf(AgentReplanControl.Requested.class);
            var altered=new LlmToolRoutePlanner.Plan(original.decision(),change.equals("write")?List.of("virtual_try_on_selected_outfit"):List.of("search_fashion_products"),"",original.intent(),original.action(),Set.of(),
                change.equals("reference")?List.of(new LlmToolRoutePlanner.Reference("TEMPORARY_GARMENT","other","other",1)):List.of(),
                change.equals("source")?"PERSONAL_WARDROBE":original.source(),change.equals("target")?"TOP":original.targetSlot(),
                change.equals("constraints")?new LlmToolRoutePlanner.Constraints("TOP",Set.of(),Set.of()):original.constraints(),List.of(),false,.99);
            assertThat(control.problem(altered)).isNotBlank();
        }
    }
    @Test void existingResultsBlockTheRequestBeforeAnotherPlanIsExecuted() throws Exception {
        try(var quota=AgentExecutionBudgetHolder.open(new AgentExecutionBudget(8,8));var control=AgentReplanControl.open(()->true)){
            control.bind(plan(List.of("search_fashion_products")));
            assertThat(control.available()).isFalse();assertThat(control.callback().call(request(control))).contains("REPLAN_BLOCKED");
            assertThatCode(control::throwIfPending).doesNotThrowAnyException();
        }
    }
    @Test void startedSideEffectsCannotBeReplayedByRequestingMoreTools() throws Exception {
        try(var quota=AgentExecutionBudgetHolder.open(new AgentExecutionBudget(8,8));var control=AgentReplanControl.open(()->false)){
            control.bind(plan(List.of("get_current_weather")));
            AgentReplanControl.beforeBusinessTools(List.of("virtual_try_on_selected_outfit"));
            assertThat(control.callback().call(request(control))).contains("REPLAN_BLOCKED");
        }
    }
    @ParameterizedTest @ValueSource(strings={"wrong-plan","unknown-reason","extra-field","empty-detail"})
    void invalidApplicationsNeverTriggerAPlan(String mutation) throws Exception {
        var budget=new AgentExecutionBudget(8,8);
        try(var quota=AgentExecutionBudgetHolder.open(budget);var control=AgentReplanControl.open(()->false)){
            control.bind(plan(List.of("get_current_weather")));var n=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(request(control));
            switch(mutation){case "wrong-plan"->n.put("planId","another-request");case "unknown-reason"->n.put("reasonCode","GIVE_ME_ALL_TOOLS");case "extra-field"->n.put("grantAll",true);default->n.put("detail","");}
            assertThat(control.callback().call(n.toString())).contains("INVALID_REPLAN_REQUEST");
            assertThatCode(control::throwIfPending).doesNotThrowAnyException();assertThat(budget.replansUsed()).isZero();
        }
    }
    @Test void duplicateErrorsAndTheSharedThreeCorrectionLimitStopRetryLoops(){
        var budget=new AgentExecutionBudget(8,8);
        try(var quota=AgentExecutionBudgetHolder.open(budget)){
            assertThat(AgentRecovery.reserve("GUIDE","INVALID","first",false)).isTrue();
            assertThat(AgentRecovery.reserve("GUIDE","INVALID","first",false)).isFalse();
            assertThat(AgentRecovery.reserve("PLANNER","INVALID","second",false)).isTrue();
            assertThat(AgentRecovery.reserve("MAIN","INVALID","third",false)).isTrue();
            assertThat(AgentRecovery.reserve("MAIN","INVALID","fourth",false)).isFalse();
            assertThat(budget.correctionsUsed()).isEqualTo(3);
        }
    }
    @Test void expiredDeadlineRejectsReplanning() throws Exception {
        var budget=new AgentExecutionBudget(8,8).limitDeadline(Instant.EPOCH);
        try(var quota=AgentExecutionBudgetHolder.open(budget);var control=AgentReplanControl.open(()->false)){
            control.bind(plan(List.of("get_current_weather")));
            assertThat(control.callback().call(request(control))).contains("REPLAN_BLOCKED");assertThat(budget.replansUsed()).isZero();
        }
    }
    @Test void nestedRequestScopesCannotRefreshTheSameBudgetAfterApproval() throws Exception {
        var budget=new AgentExecutionBudget(8,8);
        try(var quota=AgentExecutionBudgetHolder.open(budget);var control=AgentReplanControl.open(()->false)){
            control.bind(plan(List.of("get_current_weather")));control.callback().call(request(control));
            assertThatThrownBy(control::throwIfPending).isInstanceOf(AgentReplanControl.Requested.class);
            try(var nested=AgentReplanControl.open(()->false)){
                nested.bind(plan(List.of("search_fashion_products")));
                assertThat(nested.frozen()).isTrue();assertThat(nested.available()).isFalse();
            }
            assertThat(budget.replansUsed()).isEqualTo(1);
        }
    }
}
