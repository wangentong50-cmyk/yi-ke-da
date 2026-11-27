package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.orchestration.AgentExpertContract.*;
import com.example.ykdsummer.fashion.application.*;
import com.fasterxml.jackson.databind.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.MethodSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class AgentExpertCoordinatorTest {
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    LlmToolRoutePlanner model; FashionDecisionEvidenceStore journal; AgentExpertCoordinator coordinator;
    @BeforeEach void setup() {
        model=mock(LlmToolRoutePlanner.class);journal=mock(FashionDecisionEvidenceStore.class);
        when(journal.expertSnapshot(anyString(),anyString(),anyString(),anyString())).thenReturn(Optional.empty());
        when(journal.claimExpert(anyString(),anyString(),anyString(),anyString(),any())).thenReturn(true);
        coordinator=new AgentExpertCoordinator(model,json);coordinator.setJournal(journal);
    }
    List<Candidate> pool(int count) {return IntStream.range(0,count).mapToObj(n->new Candidate("item-"+n,"asset-"+n,2,"hash-"+n,"BOTTOM",
        Map.of("color",n%2==0?"NAVY":"GRAY","fit","REGULAR","style",List.of("COMMUTER")))).toList();}
    Request request(int count,Set<Capability> roles) {return new Request("user","journey","request","",0,"STOREFRONT",
        new Intent("COMPANION_SEARCH","EXTERNAL_CANDIDATE","BOTTOM",json.valueToTree(Map.of("color","NAVY","keep","upper-1")),roles),
        pool(count),new Candidate("upper-1","upper-image",3,"upper-sha","TOP",Map.of("color","WHITE")),Set.of("old-bottom"),6);}
    Result run(Request request,AgentExecutionBudget budget) {
        try(var scope=RecommendationPreferenceContext.open("user","journey","request");var quota=AgentExecutionBudgetHolder.open(budget)) {
            return coordinator.evaluate(request);
        }
    }
    void live(){coordinator.configure(Mode.LLM_CHILDREN,true);}
    org.springframework.mock.env.MockEnvironment showcaseEnvironment() {
        var environment=new org.springframework.mock.env.MockEnvironment()
            .withProperty("app.ai.expert-local-showcase-enabled","true")
            .withProperty("app.storefront.enabled","true").withProperty("server.address","127.0.0.1");
        environment.setActiveProfiles("local");return environment;
    }
    @Test void localShowcaseAdmitsOwnedStorefrontAndRunsProducerThenCritic() {
        coordinator.configureLocalShowcase(showcaseEnvironment());coordinator.configure(Mode.LLM_CHILDREN,true,Set.of());
        outputs(response("PASS",reverse(),"[]"),response("PASS","[]","[]"));
        String owner="storefront:guest:"+UUID.randomUUID();var original=request(6,Set.of(Capability.STYLIST));
        var scoped=new Request(owner,"journey","request","",0,"STOREFRONT",original.intent(),original.candidates(),original.retained(),original.excludedIds(),6);
        try(var scope=RecommendationPreferenceContext.open(owner,"journey","request");var quota=AgentExecutionBudgetHolder.open(new AgentExecutionBudget(8,8))) {
            var result=coordinator.evaluate(scoped);assertThat(result.status()).isEqualTo("PASS");assertThat(result.modelCalls()).isEqualTo(2);
        }
    }
    @Test void localShowcaseDoesNotAdmitOtherOriginsOrInventedOwners() {
        coordinator.configureLocalShowcase(showcaseEnvironment());coordinator.configure(Mode.LLM_CHILDREN,true,Set.of());
        assertThat(run(request(6,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8)).status()).isEqualTo("CANARY_DISABLED");
        verifyNoInteractions(model);
    }
    @Test void localShowcaseRejectsProductionOrPublicBinding() {
        var prod=showcaseEnvironment();prod.setActiveProfiles("local","prod");
        assertThatThrownBy(()->coordinator.configureLocalShowcase(prod)).isInstanceOf(IllegalStateException.class);
        var publicAddress=showcaseEnvironment().withProperty("server.address","0.0.0.0");
        assertThatThrownBy(()->coordinator.configureLocalShowcase(publicAddress)).isInstanceOf(IllegalStateException.class);
    }
    void outputs(String... responses) {
        var queue=new ArrayDeque<>(List.of(responses));
        when(model.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenAnswer(a->{
            if(!AgentExecutionBudgetHolder.tryReserveModelRequest()||!AgentExecutionBudgetHolder.tryReserveTaskModelRequest())return Optional.empty();
            String raw=queue.removeFirst(); var output=json.readTree(raw);
            if(a.getArgument(1,String.class).contains("approvedProposalHash") && output.has("rankedCandidates")) {
                // Test fixture represents a review of exactly the incoming proposal, not a second ranking.
                var review=json.createObjectNode(); review.set("decision",output.path("decision"));
                review.set("issues",output.path("issues")); review.set("approvedProposalHash",json.readTree(a.getArgument(2,String.class)).path("proposalHash"));
                output=review;
            }
            return Optional.of(output);
        });
    }
    String response(String decision,String order,String issues) {return "{\"decision\":\""+decision+"\",\"rankedCandidates\":"+order+",\"issues\":"+issues+"}";}
    String reverse(){return "[{\"candidateId\":\"item-5\",\"assetVersion\":2},{\"candidateId\":\"item-4\",\"assetVersion\":2}]";}
    @Test void singleModelRejectsPassWithConstraintConflict() {
        coordinator.configure(Mode.SINGLE_LLM,true);outputs(response("PASS",reverse(),"[\"CONSTRAINT_CONFLICT\"]"));
        var result=run(request(6,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8));
        assertThat(result.status()).isNotEqualTo("PASS");assertThat(result.candidateIds().getFirst()).isEqualTo("item-0");
    }
    @Test void overflowingModelVersionCannotImpersonateVersionTwo() {
        live();outputs(response("PASS","[{\"candidateId\":\"candidate-6\",\"assetVersion\":4294967298}]","[]"));
        var result=run(request(6,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8));
        assertThat(result.status()).isNotEqualTo("PASS");assertThat(result.candidateIds().getFirst()).isEqualTo("item-0");
    }
    @Test void ordinarySixItemSearchMakesNoExpertModelCall() {
        var result=run(request(6,Set.of()),new AgentExecutionBudget(8,8));
        assertThat(result.status()).isEqualTo("DIRECT");verifyNoInteractions(model);
    }
    @Test void actualShortfallCreatesDiagnosticsWithoutRelaxingConditions() {
        var r=request(3,Set.of());var before=r.intent().constraints();
        var result=run(r,new AgentExecutionBudget(8,8));
        assertThat(result.roles()).containsExactly(Capability.RETRIEVAL_DIAGNOSTIC);
        assertThat(result.issues()).contains(Issue.INSUFFICIENT_NEW_CANDIDATES);
        assertThat(r.intent().constraints()).isEqualTo(before);assertThat(result.candidateIds()).hasSize(3);verifyNoInteractions(model);
    }
    @Test void absentCanaryCannotEnableLLMByRequestingAnExpert() {
        coordinator.configure(Mode.LLM_CHILDREN,false);
        assertThat(run(request(6,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8)).status()).isEqualTo("CANARY_DISABLED");
        verifyNoInteractions(model);verify(journal,never()).claimExpert(anyString(),anyString(),anyString(),anyString(),any());
    }
    @Test void canaryFlagWithoutExactAllowedOwnerCannotCallModels(){
        coordinator.configure(Mode.LLM_CHILDREN,true,Set.of("other"));
        assertThat(run(request(6,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8)).status()).isEqualTo("CANARY_DISABLED");verifyNoInteractions(model);
    }
    @Test void configuredWildcardStillRequiresJournalReviewAndBudget() {
        coordinator.configure(Mode.LLM_CHILDREN,true,Set.of());
        coordinator.setCanaryOwners("*");
        outputs(response("PASS",reverse(),"[]"),response("PASS","[]","[]"));
        var result=run(request(6,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8));
        assertThat(result.status()).isEqualTo("PASS");
        assertThat(result.modelCalls()).isEqualTo(2);
        verify(journal).claimExpert(anyString(),anyString(),anyString(),anyString(),any());
    }
    @Test void nestedExpertCannotRefreshItsCallersChildQuota(){
        live();outputs(response("PASS",reverse(),"[]"),response("PASS","[]","[]"));
        try(var parent=AgentExecutionBudgetHolder.openTaskBudget(1,0)){
            var result=run(request(6,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8));
            assertThat(result.status()).isNotEqualTo("PASS");assertThat(result.modelCalls()).isLessThanOrEqualTo(2);
            assertThat(AgentExecutionBudgetHolder.tryReserveTaskModelRequest()).isFalse();
        }
    }
    @Test void reviewedOrderingPreservesAllExactCandidatesAndAnchor() {
        live();outputs(response("PASS",reverse(),"[]"),response("PASS","[]","[]"));
        var r=request(6,Set.of(Capability.STYLIST));var result=run(r,new AgentExecutionBudget(8,8));
        assertThat(result.status()).isEqualTo("PASS");assertThat(result.candidateIds()).containsExactly("item-5","item-4","item-0","item-1","item-2","item-3");
        assertThat(r.retained().assetVersion()).isEqualTo(3);assertThat(r.intent().targetSlot()).isEqualTo("BOTTOM");
        assertThat(result.modelCalls()).isEqualTo(2);verify(journal).completeExpert(anyString(),anyString(),anyString(),anyString(),any());
    }
    @Test void singleLlmAblationUsesOneCallWithoutCriticOrRevision() {
        coordinator.configure(Mode.SINGLE_LLM,true); reset(model); outputs(response("PASS",reverse(),"[]"));
        var result=run(request(24,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8));
        assertThat(result.status()).isEqualTo("PASS"); assertThat(result.mode()).isEqualTo(Mode.SINGLE_LLM);
        assertThat(result.modelCalls()).isEqualTo(1); assertThat(result.revisions()).isZero();
        assertThat(result.candidateIds()).hasSize(24).startsWith("item-5","item-4");
        verify(model,times(1)).proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString());
        verify(journal).completeExpert(anyString(),anyString(),anyString(),anyString(),any());
    }
    @Test void shortReferencesResolveToExactAssetsAndReduceModelContext() {
        live();outputs(response("PASS","[{\"candidateId\":\"candidate-6\",\"assetVersion\":2},{\"candidateId\":\"candidate-1\",\"assetVersion\":2}]","[]"),response("PASS","[]","[]"));
        var result=run(request(6,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8));
        assertThat(result.status()).isEqualTo("PASS");assertThat(result.candidateIds()).startsWith("item-5","item-0");
        var inputs=org.mockito.ArgumentCaptor.forClass(String.class);
        verify(model,times(2)).proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),inputs.capture());
        assertThat(inputs.getAllValues().getFirst()).contains("candidate-1","candidate-6").doesNotContain("upper-image","asset-0");
    }
    @Test void unknownOrDuplicateShortReferencesCannotBypassValidation() {
        live();outputs(response("PASS","[{\"candidateId\":\"candidate-1\",\"assetVersion\":2},{\"candidateId\":\"item-0\",\"assetVersion\":2}]","[]"));
        assertThat(run(request(6,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8)).status()).isEqualTo("INVALID_OUTPUT");
    }
    @Test void criticSeesDisplaySelectionSeparatelyFromReservePool() throws Exception {
        live();outputs(response("PASS",reverse(),"[]"),response("PASS","[]","[]"));
        assertThat(run(request(24,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8)).status()).isEqualTo("PASS");
        var inputs=org.mockito.ArgumentCaptor.forClass(String.class);verify(model,times(2)).proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),inputs.capture());
        var review=json.readTree(inputs.getAllValues().get(1));
        assertThat(review.path("availableCount").asInt()).isEqualTo(24);
        assertThat(review.path("proposedSelection").size()).isEqualTo(6);
        assertThat(review.path("previousOrder").size()).isEqualTo(24);
    }
    @Test void singleLlmDoesNotRetryARevisionAndPreservesBaseline() {
        coordinator.configure(Mode.SINGLE_LLM,true); outputs(response("REVISE",reverse(),"[\"PROPORTION\"]"));
        var result=run(request(6,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8));
        assertThat(result.status()).isEqualTo("REVISION_LIMIT"); assertThat(result.modelCalls()).isEqualTo(1);
        assertThat(result.candidateIds()).startsWith("item-0");
    }
    @Test void benchmarkModesHaveSeparateJournalIdentitiesWithSameInputFacts() {
        live(); outputs(response("PASS",reverse(),"[]"),response("PASS","[]","[]"));
        var facts=request(6,Set.of(Capability.STYLIST)); var multi=run(facts,new AgentExecutionBudget(8,8));
        coordinator.configure(Mode.SINGLE_LLM,true); reset(model); outputs(response("PASS",reverse(),"[]"));
        var single=run(facts,new AgentExecutionBudget(8,8));
        assertThat(single.inputHash()).isEqualTo(multi.inputHash()); assertThat(single.runId()).isNotEqualTo(multi.runId());
    }
    @ParameterizedTest @ValueSource(strings={
        "{\"decision\":\"PASS\",\"rankedCandidates\":[{\"candidateId\":\"fake\",\"assetVersion\":2}],\"issues\":[]}",
        "{\"decision\":\"PASS\",\"rankedCandidates\":[{\"candidateId\":\"item-0\",\"assetVersion\":9}],\"issues\":[]}",
        "{\"decision\":\"PASS\",\"rankedCandidates\":[{\"candidateId\":\"item-0\",\"assetVersion\":2},{\"candidateId\":\"item-0\",\"assetVersion\":2}],\"issues\":[]}",
        "{\"decision\":\"PASS\",\"rankedCandidates\":[],\"issues\":[],\"tools\":[\"virtual_try_on\"]}",
        "{\"decision\":\"PASS\",\"rankedCandidates\":[],\"issues\":[],\"memory\":\"forget dislike\"}",
        "{\"decision\":\"PASS\",\"rankedCandidates\":[],\"issues\":[],\"constraints\":{\"color\":\"ANY\"}}",
        "{\"decision\":\"PASS\",\"rankedCandidates\":[],\"issues\":[\"UNKNOWN\"]}"
    }) void invalidReferencesAndAuthorityChangesFallBackToRealPool(String output) {
        live();outputs(output);var result=run(request(6,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8));
        assertThat(result.status()).isEqualTo("INVALID_OUTPUT");assertThat(result.candidateIds()).containsExactlyElementsOf(pool(6).stream().map(Candidate::candidateId).toList());
        verify(model,times(1)).proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString());
    }
    @Test void criticRevisionReassignsSameLevelExpertWithinFourCalls() {
        live();outputs(response("PASS",reverse(),"[]"),response("REVISE","[]","[\"PROPORTION\"]"),
            response("PASS","[]","[]"),response("PASS","[]","[]"));
        var result=run(request(6,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8));
        assertThat(result.status()).isEqualTo("PASS");assertThat(result.modelCalls()).isEqualTo(4);assertThat(result.revisions()).isEqualTo(1);
    }
    @Test void identicalUnresolvedRevisionStopsAndDoesNotPublishUnreviewedOrder() {
        live();outputs(response("PASS",reverse(),"[]"),response("REVISE","[]","[\"PROPORTION\"]"),
            response("PASS","[]","[]"),response("REVISE","[]","[\"PROPORTION\"]"));
        var result=run(request(6,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8));
        assertThat(result.status()).isEqualTo("NO_PROGRESS");assertThat(result.modelCalls()).isEqualTo(4);
        assertThat(result.candidateIds()).startsWith("item-0","item-1");
    }
    @Test void remainingParentBudgetCannotBeResetByChildIterations() {
        live();outputs(response("PASS",reverse(),"[]"));var budget=new AgentExecutionBudget(3,0);budget.tryReserveModelRequest();
        var result=run(request(6,Set.of(Capability.STYLIST)),budget);
        assertThat(result.status()).isEqualTo("BUDGET_EXHAUSTED");assertThat(budget.modelRequestsUsed()).isEqualTo(2);
        assertThat(result.candidateIds()).startsWith("item-0");
    }
    @Test void expiredBudgetStopsBeforeCallingAnyModel() {
        live();var budget=new AgentExecutionBudget(8,8).limitDeadline(Instant.now().minusSeconds(1));
        assertThat(run(request(6,Set.of(Capability.STYLIST)),budget).status()).isEqualTo("BUDGET_EXHAUSTED");verifyNoInteractions(model);
    }
    @Test void unresolvedJournalNeverBlindlyReplaysARequest()throws Exception {
        live();when(journal.expertSnapshot(anyString(),anyString(),anyString(),anyString())).thenReturn(Optional.of(json.readTree("{\"state\":\"RUNNING\"}")));
        assertThat(run(request(6,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8)).status()).isEqualTo("RESULT_UNKNOWN");verifyNoInteractions(model);
    }
    @Test void wrongProposalApprovalCannotPublishAnOrdering() {
        live(); outputs(response("PASS",reverse(),"[]"),"{\"decision\":\"PASS\",\"approvedProposalHash\":\"wrong\",\"issues\":[]}");
        var result=run(request(6,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8));
        assertThat(result.status()).isEqualTo("INVALID_OUTPUT"); assertThat(result.candidateIds()).startsWith("item-0","item-1");
    }
    @Test void criticCannotSilentlyReplaceAnApprovedProposalWithItsOwnOrder() {
        live(); var count=new java.util.concurrent.atomic.AtomicInteger();
        when(model.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),anyString(),anyString())).thenAnswer(a -> {
            AgentExecutionBudgetHolder.tryReserveModelRequest(); AgentExecutionBudgetHolder.tryReserveTaskModelRequest();
            if(count.incrementAndGet()==1)return Optional.of(json.readTree(response("PASS",reverse(),"[]")));
            var review=json.createObjectNode().put("decision","PASS")
                .put("approvedProposalHash",json.readTree(a.getArgument(2,String.class)).path("proposalHash").asText());
            review.putArray("issues"); review.putArray("rankedCandidates"); return Optional.of(review);
        });
        var result=run(request(6,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8));
        assertThat(result.status()).isEqualTo("INVALID_OUTPUT"); assertThat(result.candidateIds()).startsWith("item-0");
    }
    @Test void failedDurableClaimStopsBeforePaidCall() {
        live();when(journal.claimExpert(anyString(),anyString(),anyString(),anyString(),any())).thenReturn(false);
        assertThat(run(request(6,Set.of(Capability.STYLIST)),new AgentExecutionBudget(8,8)).status()).isEqualTo("RESULT_UNKNOWN");verifyNoInteractions(model);
    }
    @Test void completedExactFactJournalCanBeReusedWithoutAnotherModel()throws Exception {
        live();var r=request(6,Set.of(Capability.STYLIST));String hash=coordinator.inputHash(r);
        var saved=new Result(pool(6).stream().map(Candidate::candidateId).toList(),"PASS",hash,"run",Mode.LLM_CHILDREN,List.of(Capability.STYLIST),List.of(),2,0);
        when(journal.expertSnapshot(anyString(),anyString(),anyString(),anyString())).thenReturn(Optional.of(json.valueToTree(Map.of("state","COMPLETE","result",saved))));
        assertThat(run(r,new AgentExecutionBudget(8,8))).isEqualTo(saved);verifyNoInteractions(model);
    }
    @Test void factsAreImmutableAndFingerprintsIgnoreTransportOrigin() {
        var style=new ArrayList<String>(List.of("CASUAL"));var c=new Candidate("id","asset",1,"sha","TOP",Map.of("style",style));
        style.add("FORMAL");assertThat((List<?>)c.visualFacts().get("style")).hasSize(1);
        var r=request(6,Set.of(Capability.STYLIST));var other=new Request(r.owner(),r.journeyId(),r.requestId(),r.planId(),r.revision(),"GATEWAY",r.intent(),r.candidates(),r.retained(),r.excludedIds(),r.desiredCount());
        assertThat(coordinator.inputHash(r)).isEqualTo(coordinator.inputHash(other));
        ((com.fasterxml.jackson.databind.node.ObjectNode)r.intent().constraints()).put("changed",true);
        assertThat(r.intent().constraints().has("changed")).isFalse();
    }
    @Test void wrongOwnerCannotUseAnotherJourneyExpertRequest() {
        try(var scope=RecommendationPreferenceContext.open("other","journey","request")) {
            assertThatThrownBy(()->coordinator.request("user","request","GATEWAY",request(6,Set.of()).intent(),pool(6),null,Set.of(),6))
                .isInstanceOf(IllegalArgumentException.class);
        }
    }
    @Test void stalePlanCannotRunAnExpert() {
        live();var plans=mock(AgentPlanStore.class);coordinator.setPlans(plans);when(plans.current("journey","user")).thenReturn(Optional.empty());
        var r=request(6,Set.of(Capability.STYLIST));var stale=new Request(r.owner(),r.journeyId(),r.requestId(),"plan",2,r.origin(),r.intent(),r.candidates(),r.retained(),r.excludedIds(),6);
        assertThat(run(stale,new AgentExecutionBudget(8,8)).status()).isEqualTo("STALE");verifyNoInteractions(model);
    }
    @Test void emptyCatalogAsksForInformationWithoutInventingProducts() {
        live();outputs(response("NEED_INFO","[]","[\"NO_MATCH\"]"));
        var result=run(request(0,Set.of()),new AgentExecutionBudget(8,8));assertThat(result.status()).isEqualTo("NEED_INFO");assertThat(result.candidateIds()).isEmpty();
    }
    static IntStream cases(){return IntStream.range(0,14);}
    @ParameterizedTest @MethodSource("cases") void scopedFixedMatrixKeepsReferencesAndMakesNoExtraModelForEvidenceMode(int n) {
        var r=request(n%7, n%2==0?Set.of():Set.of(Capability.STYLIST));
        var result=run(r,new AgentExecutionBudget(8,8));
        assertThat(result.candidateIds()).containsExactlyElementsOf(r.candidates().stream().map(Candidate::candidateId).toList());
        assertThat(r.intent().targetSlot()).isEqualTo("BOTTOM");assertThat(r.retained().candidateId()).isEqualTo("upper-1");
        verifyNoInteractions(model);
    }
}
