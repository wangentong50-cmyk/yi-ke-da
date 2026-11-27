package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.orchestration.AgentExpertContract.*;
import com.example.ykdsummer.fashion.application.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.openai.*;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;

/** Explicit isolated probe: real catalog/LLM/MySQL; no customer memory, selections or image submission. */
@EnabledIfEnvironmentVariable(named="AGENT_EXPERT_LIVE_TEST",matches="true")
class AgentExpertCollaborationLiveProbeTest {
    @Test void pairedModesAndDurableClaimsUseActualCatalogAndProvider() throws Exception {
        var settings=new Properties();
        for(String name:List.of("src/main/resources/application.properties","src/main/resources/application-local.properties","application-local.properties"))
            if(Files.exists(Path.of(name)))try(var reader=Files.newBufferedReader(Path.of(name))){settings.load(reader);}
        var ds=new DriverManagerDataSource(setting(settings,"app.persistence.jdbc-url"),setting(settings,"app.persistence.username"),setting(settings,"app.persistence.password"));
        var jdbc=new JdbcTemplate(ds);var json=new ObjectMapper().findAndRegisterModules();
        var api=OpenAiApi.builder().baseUrl(setting(settings,"spring.ai.openai.base-url"))
            .apiKey(setting(settings,"spring.ai.openai.api-key")).completionsPath("/chat/completions").build();
        var chat=OpenAiChatModel.builder().openAiApi(api).defaultOptions(OpenAiChatOptions.builder()
            .model(setting(settings,"app.ai.model")).reasoningEffort("none").maxTokens(4096).store(false).build()).build();
        var planner=new LlmToolRoutePlanner(chat,json,Duration.ofSeconds(60));
        planner.setPlanningReasoningEffort("none");
        var journal=new FashionDecisionEvidenceStore(jdbc,json);
        var coordinator=new AgentExpertCoordinator(planner,json);coordinator.setJournal(journal);
        String owner="expert-probe:"+UUID.randomUUID(),journey=UUID.randomUUID().toString();
        var catalog=jdbc.query("""
            SELECT CONCAT('DATASET-',l.reference_code,'-',g.item_index) code,
                COALESCE(NULLIF(g.cutout_asset_id,''),l.image_asset_id) asset,
                IF(COALESCE(g.cutout_asset_id,'')='',l.image_asset_version,g.cutout_asset_version) version,
                l.sha256,g.category_code,g.color_primary,g.fit_code,g.pattern_code,g.style_tags_json,g.sub_category_code
            FROM fashion_reference_garments g JOIN fashion_reference_looks l ON l.id=g.reference_look_id
            WHERE l.reference_status='ACTIVE' AND g.category_code IN ('TOP','BOTTOM')
            ORDER BY g.id LIMIT 100
            """,(rs,n)->new Candidate(rs.getString("code"),rs.getString("asset"),rs.getInt("version"),rs.getString("sha256"),
                rs.getString("category_code"),Map.of("color",rs.getString("color_primary"),"fit",rs.getString("fit_code"),
                    "pattern",rs.getString("pattern_code"),"style",rs.getString("style_tags_json"),"subCategory",rs.getString("sub_category_code"))));
        var top=catalog.stream().filter(c->"TOP".equals(c.category())).findFirst().orElseThrow();
        var pants=catalog.stream().filter(c->"BOTTOM".equals(c.category())).limit(6).toList();assertThat(pants).hasSize(6);
        var rows=new ArrayList<Map<String,Object>>();var checks=new LinkedHashMap<String,Object>();
        try {
            for(int caseNo=0;caseNo<4;caseNo++) {
                var pool=caseNo==2?pants.subList(0,3):caseNo==3?List.<Candidate>of():pants;
                var roles=caseNo==0?Set.<Capability>of():Set.of(Capability.STYLIST);
                String request="case-"+caseNo;
                try(var scope=RecommendationPreferenceContext.open(owner,journey,request)) {
                    var intent=new Intent("COMPANION_SEARCH","EXTERNAL_CANDIDATE","BOTTOM",json.valueToTree(Map.of(
                        "scene",caseNo%2==0?"日常休闲":"通勤","keep",top.candidateId(),"allowRelaxation",false)),roles);
                    var facts=coordinator.request(owner,request,"ISOLATED_PROBE",intent,pool,top,Set.of(),6);
                    for(Mode mode:Mode.values()) {
                        coordinator.configure(mode,mode==Mode.LLM_CHILDREN||mode==Mode.SINGLE_LLM,Set.of(owner));
                        var budget=new AgentExecutionBudget(8,8).limitDeadline(Instant.now().plusSeconds(145));
                        long start=System.nanoTime();Result result;
                        try(var quota=AgentExecutionBudgetHolder.open(budget)){result=coordinator.evaluate(facts);}
                        assertThat(result.candidateIds()).containsExactlyInAnyOrderElementsOf(pool.stream().map(Candidate::candidateId).toList());
                        assertThat(result.modelCalls()).isLessThanOrEqualTo(4);assertThat(facts.retained()).isEqualTo(top);
                        if(mode==Mode.DIRECT||mode==Mode.DETERMINISTIC_CHILDREN||(roles.isEmpty()&&pool.size()==6))assertThat(result.modelCalls()).isZero();
                        if((mode==Mode.LLM_CHILDREN||mode==Mode.SINGLE_LLM)&&!roles.isEmpty())assertThat(result.modelCalls()).isPositive();
                        if(caseNo==1&&(mode==Mode.LLM_CHILDREN||mode==Mode.SINGLE_LLM))assertThat(result.status()).isEqualTo("PASS");
                        if(caseNo==1&&mode==Mode.LLM_CHILDREN)assertThat(result.modelCalls()).isGreaterThanOrEqualTo(2);
                        var row=new LinkedHashMap<String,Object>();row.put("caseId",request);row.put("mode",mode);row.put("inputHash",result.inputHash());
                        row.put("elapsedMs",(System.nanoTime()-start)/1_000_000);row.put("modelRequests",result.modelCalls());
                        row.put("contractViolations",0);row.put("customerWrites",0);row.put("reviewSource","UNREVIEWED");row.put("status",result.status());
                        row.put("measurementScope","EXPERT_STAGE_CONTRACT");row.put("cost",null);row.put("pricingSource","UNAVAILABLE");
                        row.put("candidateIds",result.candidateIds());row.put("retainedAssetId",top.assetId());row.put("retainedVersion",top.assetVersion());
                        var stepRows=result.runId().isBlank()?List.<String>of():jdbc.queryForList("SELECT snapshot_json FROM fashion_recommendation_decisions WHERE journey_id=? AND scoped_user_id=? AND request_id=? AND decision_kind='EXPERT_STEP'",String.class,journey,owner,request);
                        long tokens=0;boolean reported=!stepRows.isEmpty();
                        for(String raw:stepRows){var usage=json.readTree(raw).path("usage");tokens+=usage.path("totalTokens").asLong();reported&=usage.path("reported").asBoolean();}
                        row.put("totalTokens",tokens);row.put("usageReported",reported);
                        rows.add(row);
                        if(mode==Mode.LLM_CHILDREN&&!roles.isEmpty()){
                            var replayBudget=new AgentExecutionBudget(8,8);
                            try(var quota=AgentExecutionBudgetHolder.open(replayBudget)){
                                assertThat(coordinator.evaluate(facts)).isEqualTo(result);assertThat(replayBudget.modelRequestsUsed()).isZero();
                            }
                            assertThat(new FashionDecisionEvidenceStore(jdbc,json).expertSnapshot(journey,owner,request,result.runId())).isPresent();
                        }
                    }
                }
            }
            checks.put("realProviderAndCatalog",true);checks.put("resultReuseAfterStoreRecreation",true);
            String runId=UUID.randomUUID().toString();
            try(var scope=RecommendationPreferenceContext.open(owner,journey,"unknown")){
                assertThat(journal.claimExpert(journey,owner,"unknown",runId,Map.of("state","RUNNING"))).isTrue();
                assertThat(journal.claimExpert(journey,owner,"unknown",runId,Map.of("state","RUNNING"))).isFalse();
                assertThat(new FashionDecisionEvidenceStore(jdbc,json).expertSnapshot(journey,owner,"unknown",runId).orElseThrow().path("state").asText()).isEqualTo("RUNNING");
                journal.completeExpert(journey,owner,"unknown",runId,Map.of("state","COMPLETE","marker",1));
                journal.completeExpert(journey,owner,"unknown",runId,Map.of("state","COMPLETE","marker",2));
                assertThat(journal.expertSnapshot(journey,owner,"unknown",runId).orElseThrow().path("marker").asInt()).isEqualTo(1);
            }
            try(var scope=RecommendationPreferenceContext.open(owner+":other",journey,"unknown")){
                assertThat(journal.expertSnapshot(journey,owner+":other","unknown",runId)).isEmpty();
                assertThatThrownBy(()->journal.expertSnapshot(journey,owner,"unknown",runId)).isInstanceOf(IllegalArgumentException.class);
            }
            checks.put("atomicClaimAndCompletion",true);checks.put("ownerIsolation",true);checks.put("humanQualityReviewed",false);
            var steps=jdbc.queryForList("SELECT snapshot_json FROM fashion_recommendation_decisions WHERE journey_id=? AND scoped_user_id=? AND decision_kind='EXPERT_STEP'",String.class,journey,owner);
            checks.put("expertSteps",steps.stream().map(s->{try{return json.readTree(s);}catch(Exception e){throw new IllegalStateException(e);}}).toList());
            Files.writeString(Path.of("target/expert-live-mode-runs.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(rows));
            Files.writeString(Path.of("target/expert-live-checks.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(checks));
        } finally {planner.shutdown();}
    }
    private static String setting(Properties settings,String key){
        return resolve(settings,settings.getProperty(key,""),new HashSet<>(Set.of(key)),0);
    }
    private static String resolve(Properties settings,String raw,Set<String> trail,int depth){
        if(depth>32)throw new IllegalArgumentException("Configuration nesting exceeded");
        var pattern=java.util.regex.Pattern.compile("\\$\\{([^{}]*)}");
        while(raw.contains("${")){
            var match=pattern.matcher(raw);String before=raw;
            raw=match.replaceAll(m->{String expression=m.group(1);int colon=expression.indexOf(':');
                String name=colon<0?expression:expression.substring(0,colon),fallback=colon<0?"":expression.substring(colon+1);
                if(trail.contains(name))throw new IllegalArgumentException("Configuration cycle");
                var nested=new HashSet<>(trail);nested.add(name);
                return java.util.regex.Matcher.quoteReplacement(resolve(settings,System.getenv().getOrDefault(name,settings.getProperty(name,fallback)),nested,depth+1));});
            if(raw.equals(before))throw new IllegalArgumentException("Unresolved configuration");
        }return raw;
    }
}
