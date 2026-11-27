package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Durable planning state. Business receipts and versioned assets remain authoritative. */
@Service
@ConditionalOnProperty(name={"app.persistence.enabled","app.storefront.enabled","app.ai.plan-enabled"},havingValue="true",matchIfMissing=false)
public class AgentPlanStore {
    public static final String POLICY="agent-plan-v1";
    private static final Set<String> TERMINAL=Set.of("COMPLETED","CANCELLED","EXPIRED","SUPERSEDED");
    private static final Set<String> ACTIONS=Set.of("PREPARE_ANCHOR","RETRIEVE","SELECT","COMPOSE","CONFIRM","SUBMIT","RECEIPT","PUBLISH");
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;
    private AgentExperienceStore experiences;
    private com.example.ykdsummer.localchat.LocalChatEventStore deliveryEvents;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setDeliveryEvents(com.example.ykdsummer.localchat.LocalChatEventStore value){deliveryEvents=value;}
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setExperiences(AgentExperienceStore value){experiences=value;}
    public AgentPlanStore(JdbcTemplate jdbc,TransactionTemplate transactions,ObjectMapper json){this.jdbc=jdbc;this.transactions=transactions;this.json=json;}

    public record Plan(String planId,String journeyId,String owner,String goalAction,String mode,String status,int revision,
            String factVersion,JsonNode goal,int modelRequestsUsed,int toolRoundsUsed,int iterationCount){}
    public record Binding(String planId,int revision){}

    public Optional<Plan> current(String journey,String user) {
        return jdbc.query("SELECT p.* FROM agent_plans p JOIN storefront_journeys j ON j.id=p.journey_id WHERE p.journey_id=? AND p.scoped_user_id=? AND j.scoped_user_id=p.scoped_user_id AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6) AND p.expires_at>CURRENT_TIMESTAMP(6) ORDER BY CASE WHEN p.status IN ('CANCELLED','EXPIRED','SUPERSEDED') THEN 1 ELSE 0 END,p.created_at DESC,p.plan_id DESC LIMIT 1",
                (rs,n)->new Plan(rs.getString("plan_id"),rs.getString("journey_id"),rs.getString("scoped_user_id"),rs.getString("goal_action"),rs.getString("mode"),rs.getString("status"),rs.getInt("revision"),rs.getString("fact_version"),parse(rs.getString("goal_json")),rs.getInt("model_requests_used"),rs.getInt("tool_rounds_used"),rs.getInt("iteration_count")),journey,user).stream().findFirst();
    }
    private void owned(String journey,String user) {
        var ids=jdbc.queryForList("SELECT id FROM storefront_journeys WHERE id=? AND scoped_user_id=? AND ended_at IS NULL AND expires_at>CURRENT_TIMESTAMP(6) FOR UPDATE",String.class,journey,user);
        if(ids.size()!=1)throw new IllegalArgumentException("Planning journey is inactive or not owned");
    }
    public Optional<Binding> binding(String journey,String user,String request) {
        return jdbc.query("SELECT plan_id,revision FROM agent_plan_operations WHERE journey_id=? AND scoped_user_id=? AND request_id=?",
                (rs,n)->new Binding(rs.getString(1),rs.getInt(2)),journey,user,request).stream().findFirst();
    }
    public void begin(String journey,String user,String request) {
        transactions.executeWithoutResult(tx->{owned(journey,user);current(journey,user).filter(p->!TERMINAL.contains(p.status()))
                .ifPresent(p->jdbc.update("INSERT IGNORE INTO agent_plan_operations(journey_id,request_id,scoped_user_id,plan_id,revision,state) VALUES(?,?,?,?,?,'PLANNING')",journey,request,user,p.planId(),p.revision()));});
    }
    private void bind(String journey,String user,String request,String plan,int revision) {
        jdbc.update("INSERT INTO agent_plan_operations(journey_id,request_id,scoped_user_id,plan_id,revision) VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE plan_id=VALUES(plan_id),revision=VALUES(revision),state=CASE WHEN state='PLANNING' THEN 'RUNNING' ELSE state END",journey,request,user,plan,revision);
    }

    /** Called only after a backend-validated semantic decision, never on raw customer words. */
    public void accept(String journey,String user,String request,String action,Map<String,Object> facts,boolean newGoal) {
        if(action==null||!action.matches("[A-Z_]{1,80}"))throw new IllegalArgumentException("Invalid semantic plan action");
        transactions.executeWithoutResult(tx->{
            owned(journey,user);
            Plan prior=current(journey,user).orElse(null);
            Map<String,Object> merged=new LinkedHashMap<>();
            if(prior!=null&&!newGoal&&!TERMINAL.contains(prior.status()))merged.putAll(json.convertValue(prior.goal(),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}));
            merged.putAll(facts);
            JsonNode goal=json.valueToTree(merged);
            if(merged.size()>80||encode(goal).length()>24000)throw new IllegalArgumentException("Plan input exceeds budget");
            String fingerprint=AgentContextEnvelope.of(user,journey,merged,json).factVersion();
            List<AgentPlanGraph.Step> graph=graph(action,merged);
            if(prior==null||TERMINAL.contains(prior.status())||newGoal) {
                if(prior!=null&&!TERMINAL.contains(prior.status()))jdbc.update("UPDATE agent_plans SET status='SUPERSEDED' WHERE plan_id=? AND revision=?",prior.planId(),prior.revision());
                String id=UUID.randomUUID().toString();
                jdbc.update("INSERT INTO agent_plans(plan_id,journey_id,scoped_user_id,goal_action,mode,status,fact_version,policy_version,goal_json,expires_at) VALUES(?,?,?,?,?,'VALIDATED',?,?,?,TIMESTAMPADD(MINUTE,30,CURRENT_TIMESTAMP(6)))",
                        id,journey,user,action,"CONTINUOUS",fingerprint,POLICY,encode(goal));
                addSteps(id,1,graph,Set.of());
                revision(id,1,0,request,"NEW_GOAL",Set.of());
                jdbc.update("UPDATE agent_plan_revisions SET changes_json=? WHERE plan_id=? AND revision=1",encode(Map.of("goal",goal,"factVersion",fingerprint,"addedSteps",graph.stream().map(AgentPlanGraph.Step::id).toList(),"policyVersion",POLICY)),id);
                bind(journey,user,request,id,1);
                // Include calls made before the semantic decision activated Plan Mode.
                AgentExecutionBudgetHolder.current().ifPresent(b->{
                    jdbc.update("UPDATE agent_plans SET model_requests_used=?,tool_rounds_used=? WHERE plan_id=?",b.modelRequestsUsed(),b.toolRoundsUsed(),id);
                    jdbc.update("UPDATE agent_plan_operations SET model_reservations=?,tool_reservations=?,budget_recorded=FALSE WHERE journey_id=? AND request_id=? AND scoped_user_id=?",b.modelRequestsUsed(),b.toolRoundsUsed(),journey,request,user);
                });
                return;
            }
            if(prior.factVersion().equals(fingerprint)) {bind(journey,user,request,prior.planId(),prior.revision());return;}
            List<AgentPlanGraph.Step> previous=steps(prior);
            Set<String> completed=new HashSet<>(jdbc.queryForList("SELECT step_id FROM agent_plan_steps WHERE plan_id=? AND revision=? AND status='SUCCEEDED'",String.class,prior.planId(),prior.revision()));
            Set<String> reused=AgentPlanGraph.reusable(previous,graph,completed);
            int next=prior.revision()+1;
            int changed=jdbc.update("UPDATE agent_plans SET revision=?,fact_version=?,goal_action=?,goal_json=?,status='VALIDATED',expires_at=TIMESTAMPADD(MINUTE,30,CURRENT_TIMESTAMP(6)) WHERE plan_id=? AND revision=? AND scoped_user_id=?",
                    next,fingerprint,action,encode(goal),prior.planId(),prior.revision(),user);
            if(changed!=1)throw new IllegalStateException("Plan revision conflict");
            addSteps(prior.planId(),next,graph,reused);
            for(String step:reused) {
                String refs=jdbc.queryForObject("SELECT result_refs_json FROM agent_plan_steps WHERE plan_id=? AND revision=? AND step_id=?",String.class,prior.planId(),prior.revision(),step);
                jdbc.update("UPDATE agent_plan_steps SET result_refs_json=? WHERE plan_id=? AND revision=? AND step_id=?",refs,prior.planId(),next,step);
            }
            revision(prior.planId(),next,prior.revision(),request,"SEMANTIC_REVISION",reused);
            jdbc.update("UPDATE agent_plan_revisions SET changes_json=? WHERE plan_id=? AND revision=?",encode(Map.of("goal",goal,"factVersion",fingerprint,"reusedSteps",reused,"invalidatedSteps",previous.stream().map(AgentPlanGraph.Step::id).filter(s->!reused.contains(s)).toList(),"policyVersion",POLICY)),prior.planId(),next);
            bind(journey,user,request,prior.planId(),next);
        });
    }
    private List<AgentPlanGraph.Step> graph(String action,Map<String,Object> facts) {
        String anchor=String.valueOf(facts.getOrDefault("anchorCandidateCode",""));
        String query=fingerprint(facts,List.of("query","anchorCandidateCode","anchorAssetVersion","batchRequest"));
        String selection=fingerprint(facts,List.of("selectedCandidate","selectionRequest"));
        String target=fingerprint(facts,List.of("selectedCandidate","anchorCandidateCode","sourceAssetId","sourceVersion","operation","targetSlot","references","taskTargetHash","outfitFingerprint"));
        String anchorKey=AgentContextEnvelope.sha(anchor+":"+facts.getOrDefault("anchorAssetVersion",0)+":"+facts.getOrDefault("anchorContentHash",""));
        if("IMAGE_TASK".equals(action)||Boolean.TRUE.equals(facts.get("singleTryOn")))return AgentPlanGraph.validate(List.of(
                new AgentPlanGraph.Step("confirm","CONFIRM",List.of(),target),
                new AgentPlanGraph.Step("submit","SUBMIT",List.of("confirm"),target),
                new AgentPlanGraph.Step("receipt","RECEIPT",List.of("submit"),target),
                new AgentPlanGraph.Step("publish","PUBLISH",List.of("receipt"),target)),ACTIONS);
        List<AgentPlanGraph.Step> graph=new ArrayList<>();
        if(!anchor.isBlank())graph.add(new AgentPlanGraph.Step("prepare-anchor","PREPARE_ANCHOR",List.of(),anchorKey));
        if(!"SELECT_OUTFIT".equals(action))graph.add(new AgentPlanGraph.Step("retrieve","RETRIEVE",List.of(),query));
        graph.addAll(List.of(
                new AgentPlanGraph.Step("select","SELECT","SELECT_OUTFIT".equals(action)?List.of():List.of("retrieve"),selection),
                new AgentPlanGraph.Step("compose","COMPOSE",anchor.isBlank()?List.of("select"):List.of("select","prepare-anchor"),AgentContextEnvelope.sha(selection+anchorKey)),
                new AgentPlanGraph.Step("confirm","CONFIRM",List.of("compose"),target),
                new AgentPlanGraph.Step("submit","SUBMIT",List.of("confirm"),target),
                new AgentPlanGraph.Step("receipt","RECEIPT",List.of("submit"),target),
                new AgentPlanGraph.Step("publish","PUBLISH",List.of("receipt"),target)));
        return AgentPlanGraph.validate(graph,ACTIONS);
    }
    private String fingerprint(Map<String,Object> facts,List<String> keys) {
        Map<String,Object> selected=new LinkedHashMap<>();
        keys.forEach(k->{if(facts.containsKey(k))selected.put(k,facts.get(k));});
        return AgentContextEnvelope.of("fingerprint","input",selected,json).factVersion();
    }
    public void selected(String journey,String user,String request,String candidate) {
        Plan p=current(journey,user).orElse(null);
        if(p!=null&&!TERMINAL.contains(p.status())&&candidate.equals(p.goal().path("selectedCandidate").asText())) {
            transactions.executeWithoutResult(tx->{owned(journey,user);bind(journey,user,request,p.planId(),p.revision());});
            return;
        }
        accept(journey,user,request,p==null?"SELECT_OUTFIT":p.goalAction(),Map.of("selectedCandidate",candidate,"selectionRequest",request),false);
        completeStep(journey,user,request,"select",json.valueToTree(Map.of("candidateId",candidate)));
    }
    public void invalidateSelection(String journey,String user,String request,String candidate) {
        var p=current(journey,user).orElse(null);
        if(p==null||!candidate.equals(p.goal().path("selectedCandidate").asText()))return;
        accept(journey,user,request,p.goalAction(),Map.of("selectedCandidate","","selectionRequest",request,"outfitFingerprint",""),false);
    }
    private List<AgentPlanGraph.Step> steps(Plan p) {
        return jdbc.query("SELECT step_id,action,depends_on_json,input_fingerprint FROM agent_plan_steps WHERE plan_id=? AND revision=?",
                (rs,n)->new AgentPlanGraph.Step(rs.getString(1),rs.getString(2),stringList(parse(rs.getString(3))),rs.getString(4)),p.planId(),p.revision());
    }
    private void addSteps(String id,int revision,List<AgentPlanGraph.Step> graph,Set<String> reused) {
        for(var step:graph)jdbc.update("INSERT INTO agent_plan_steps(plan_id,revision,step_id,action,status,depends_on_json,input_fingerprint,result_refs_json) VALUES(?,?,?,?,?,?,?,'[]')",
                id,revision,step.id(),step.action(),reused.contains(step.id())?"SUCCEEDED":"PENDING",encode(step.dependsOn()),step.inputFingerprint());
    }
    private void revision(String id,int next,int base,String request,String reason,Set<String> reused) {
        jdbc.update("INSERT INTO agent_plan_revisions(plan_id,revision,base_revision,request_id,reason,changes_json) VALUES(?,?,?,?,?,?)",id,next,base,request,reason,encode(Map.of("reusedSteps",reused,"policyVersion",POLICY)));
    }

    /** Returns only facts needed for continuing, no full prompts or private reasoning. */
    public Map<String,Object> context(String journey,String user) {
        return current(journey,user).map(p->{Map<String,Object> result=new LinkedHashMap<>();
            result.put("planId",p.planId());result.put("revision",p.revision());result.put("status",p.status());
            result.put("goalAction",p.goalAction());result.put("factVersion",p.factVersion());result.put("goal",p.goal());
            result.put("steps",jdbc.queryForList("SELECT step_id AS stepId,action,status,result_refs_json AS resultRefs FROM agent_plan_steps WHERE plan_id=? AND revision=?",p.planId(),p.revision()));
            result.put("modelRequestsUsed",p.modelRequestsUsed());result.put("toolRoundsUsed",p.toolRoundsUsed());
            Set<String> done=new HashSet<>(jdbc.queryForList("SELECT step_id FROM agent_plan_steps WHERE plan_id=? AND revision=? AND status='SUCCEEDED'",String.class,p.planId(),p.revision()));
            result.put("readySteps",AgentPlanGraph.ready(steps(p),done).stream().map(AgentPlanGraph.Step::id).toList());
            AgentRecoveryHint hint=recovery(journey,user);
            if(hint!=null) {
                result.put("recoveryHint",hint);
                if(experiences!=null)result.put("engineeringExperience",experiences.active(p.goalAction(),hint.code()));
            }
            result.put("policyVersion",POLICY);return result;}).orElse(Map.of());
    }
    public void observe(String kind,JsonNode facts) {
        var scope=RecommendationPreferenceContext.current();
        if(scope==null||scope.journeyId().isBlank()||scope.requestId().isBlank()||!scope.userId().startsWith("storefront:"))return;
        String journey=scope.journeyId(),user=scope.userId(),request=scope.requestId();
        switch(kind) {
            case "GUIDE_CONSTRAINTS" -> {
                Map<String,Object> safe=new LinkedHashMap<>();
                for(String key:List.of("query","anchorCandidateCode","anchorAssetVersion","anchorContentHash","overriddenPreferenceKeys"))if(facts.has(key))safe.put(key,json.convertValue(facts.get(key),Object.class));
                safe.put("batchRequest",request);
                safe.put("selectedCandidate","");safe.put("selectionRequest","");
                boolean companion=!facts.path("anchorCandidateCode").asText().isBlank();
                // Simple first searches retain their existing fast path without a new planning call.
                if(companion||current(journey,user).isPresent()) {
                    accept(journey,user,request,companion?"COMPANION_SEARCH":"SEARCH",safe,!companion);
                    completeStep(journey,user,request,"retrieve",facts.path("selected"));
                }
            }
            case "ORCHESTRATION" -> {
                if(Set.of("COMPLEX","ASYNC").contains(facts.path("taskClass").asText())) {
                    Map<String,Object> safe=new LinkedHashMap<>();
                    for(String key:List.of("action","sourcePolicy","references","targetSlot","constraints"))if(facts.has(key))safe.put(key,json.convertValue(facts.get(key),Object.class));
                    // A route describes the next operation, not a new end-to-end goal.
                    // Preserve the existing graph: selecting from an already shown page
                    // must not invent a new retrieval dependency when moving to try-on.
                    var prior=current(journey,user).filter(p->!TERMINAL.contains(p.status()));
                    // Bind the already validated temporary source before retrieval.
                    // Learning its prepared pixels later must not look like a new search anchor.
                    if(prior.isEmpty()||prior.get().goal().path("anchorCandidateCode").asText().isBlank()) {
                        var anchors=new ArrayList<JsonNode>();
                        facts.path("references").forEach(ref->{if("TEMPORARY_GARMENT".equals(ref.path("type").asText())&&!ref.path("id").asText().isBlank())anchors.add(ref);});
                        if(anchors.size()==1) {
                            safe.put("anchorCandidateCode",anchors.getFirst().path("id").asText());
                            safe.put("anchorAssetVersion",anchors.getFirst().path("version").asInt());
                        }
                    }
                    String goal=prior.map(Plan::goalAction).orElse(
                            "ASYNC".equals(facts.path("taskClass").asText())?"IMAGE_TASK":"ROUTE_PLAN");
                    accept(journey,user,request,goal,safe,false);
                }
            }
            case "RETRIEVAL" -> completeStep(journey,user,request,"retrieve",facts.path("selected"));
            case "CUTOUT_READY" -> {
                var p=current(journey,user).orElse(null);
                if(p!=null) {
                    Map<String,Object> anchor=new LinkedHashMap<>();
                    for(String key:List.of("anchorCandidateCode","anchorAssetVersion","anchorContentHash"))anchor.put(key,json.convertValue(facts.path(key),Object.class));
                    accept(journey,user,request,p.goalAction(),anchor,false);
                    completeStep(journey,user,request,"prepare-anchor",facts);
                }
            }
            case "BOARD_READY" -> completeStep(journey,user,request,"compose",facts);
            default -> { }
        }
    }
    public boolean publishIfCurrent(String user,String task,Runnable publication) {
        return Boolean.TRUE.equals(transactions.execute(tx->{
            for(String plan:jdbc.queryForList("SELECT plan_id FROM agent_plan_receipts WHERE task_id=? AND scoped_user_id=?",String.class,task,user))
                jdbc.queryForList("SELECT plan_id FROM agent_plans WHERE plan_id=? AND scoped_user_id=? FOR UPDATE",plan,user);
            if(!allowResult(user,task))return false;
            publication.run();published(user,task);return true;
        }));
    }
    public void completeStep(String journey,String user,String request,String step,JsonNode refs) {
        transactions.executeWithoutResult(tx->binding(journey,user,request).ifPresent(b->{
            String phase=operationPhase(journey,user,request);
            if("PLANNING".equals(phase)||phase.startsWith("UNBOUND_"))return;
            // Parent before child, matching result publication and plan revision.
            // UPDATE child ... EXISTS(parent) acquired these locks in the opposite order.
            var locked=jdbc.queryForList("SELECT plan_id FROM agent_plans WHERE plan_id=? AND revision=? AND scoped_user_id=? AND journey_id=? AND status NOT IN ('CANCELLED','EXPIRED','SUPERSEDED') FOR UPDATE",
                String.class,b.planId(),b.revision(),user,journey);
            if(locked.size()==1)jdbc.update("UPDATE agent_plan_steps SET status='SUCCEEDED',result_refs_json=? WHERE plan_id=? AND revision=? AND step_id=?",
                encode(refs),b.planId(),b.revision(),step);
        }));
    }
    public void checkpoint(String journey,String user,String request,String operation,String state,int http) {
        transactions.executeWithoutResult(tx->checkpointOwned(journey,user,request,operation,state,http));
    }
    private void checkpointOwned(String journey,String user,String request,String operation,String state,int http) {
        if("SELECT".equals(operation)&&http>=200&&http<400&&binding(journey,user,request).isEmpty())
            accept(journey,user,request,"SELECT_OUTFIT",Map.of("selectionRequest",request),false);
        binding(journey,user,request).ifPresent(b->{
            jdbc.queryForList("SELECT plan_id FROM agent_plans WHERE plan_id=? AND scoped_user_id=? FOR UPDATE",b.planId(),user);
            if(jdbc.update("UPDATE agent_plan_operations SET state=? WHERE journey_id=? AND request_id=? AND scoped_user_id=? AND state='PLANNING'","UNBOUND_"+state,journey,request,user)==1)return;
            int checkpointed=jdbc.update("UPDATE agent_plan_operations SET state=? WHERE journey_id=? AND request_id=? AND scoped_user_id=? AND state='RUNNING'",state,journey,request,user);
            if(checkpointed==0)return;
            String status=http>=500||"UNKNOWN".equals(state)?"RECOVERING":http>=400?"FAILED":"WAITING_USER";
            Integer running=jdbc.queryForObject("SELECT COUNT(*) FROM agent_plan_receipts WHERE plan_id=? AND revision=? AND status='RUNNING'",Integer.class,b.planId(),b.revision());
            if(http<400&&running!=null&&running>0)status="WAITING_TASK";
            jdbc.update("UPDATE agent_plans SET status=?,iteration_count=iteration_count+1 WHERE plan_id=? AND revision=? AND scoped_user_id=? AND journey_id=? AND status NOT IN ('CANCELLED','EXPIRED','COMPLETED','SUPERSEDED')",status,b.planId(),b.revision(),user,journey);
            if(experiences!=null&&http>=500)current(journey,user).ifPresent(p->experiences.record(p.planId(),p.revision(),p.goalAction(),AgentRecoveryHint.Code.RESULT_UNKNOWN,p.modelRequestsUsed(),p.toolRoundsUsed()));
            if("SELECT".equals(operation)&&http<400)completeStep(journey,user,request,"select",json.valueToTree(List.of(request)));
        });
    }
    public void recordCost(String journey,String user,String request,int models,int tools) {
        transactions.executeWithoutResult(tx->binding(journey,user,request).ifPresent(b->{
            jdbc.queryForList("SELECT plan_id FROM agent_plans WHERE plan_id=? AND scoped_user_id=? FOR UPDATE",b.planId(),user);
            var reservations=jdbc.queryForMap("SELECT model_reservations,tool_reservations,state FROM agent_plan_operations WHERE journey_id=? AND request_id=? AND scoped_user_id=? FOR UPDATE",journey,request,user);
            int claimed=jdbc.update("UPDATE agent_plan_operations SET budget_recorded=TRUE WHERE journey_id=? AND request_id=? AND scoped_user_id=? AND budget_recorded=FALSE",journey,request,user);
            String phase=String.valueOf(reservations.get("state"));
            if(claimed==1&&!"PLANNING".equals(phase)&&!phase.startsWith("UNBOUND_"))jdbc.update("UPDATE agent_plans SET model_requests_used=model_requests_used+?,tool_rounds_used=tool_rounds_used+? WHERE plan_id=? AND scoped_user_id=?",Math.max(0,models-((Number)reservations.get("model_reservations")).intValue()),Math.max(0,tools-((Number)reservations.get("tool_reservations")).intValue()),b.planId(),user);
        }));
    }
    /** The current operation lease supplies serialization; this CAS survives process death. */
    public boolean reserve(String journey,String user,String request,String kind) {
        if(!Set.of("MODEL","TOOL").contains(kind))throw new IllegalArgumentException("Invalid budget kind");
        return Boolean.TRUE.equals(transactions.execute(tx->{
            var b=binding(journey,user,request).orElse(null);if(b==null)return true;
            // Before a new turn has accepted a semantic goal, this old binding is history only.
            // Its async completion must not consume or close the independent request budget.
            if("PLANNING".equals(operationPhase(journey,user,request)))return requestRunning(journey,user,request);
            if(operationPhase(journey,user,request).startsWith("UNBOUND_"))return false;
            String column="MODEL".equals(kind)?"model_requests_used":"tool_rounds_used";
            String reservation="MODEL".equals(kind)?"model_reservations":"tool_reservations";
            int changed=jdbc.update("UPDATE agent_plans SET "+column+"="+column+"+1 WHERE plan_id=? AND revision=? AND scoped_user_id=? AND journey_id=? AND "+column+"<64 AND iteration_count<32 AND expires_at>CURRENT_TIMESTAMP(6) AND status NOT IN ('CANCELLED','EXPIRED','COMPLETED','SUPERSEDED')",b.planId(),b.revision(),user,journey);
            if(changed!=1)return false;
            jdbc.update("UPDATE agent_plan_operations SET "+reservation+"="+reservation+"+1 WHERE journey_id=? AND request_id=? AND scoped_user_id=?",journey,request,user);
            return true;
        }));
    }
    private String operationPhase(String journey,String user,String request){
        return jdbc.queryForObject("SELECT state FROM agent_plan_operations WHERE journey_id=? AND request_id=? AND scoped_user_id=?",String.class,journey,request,user);
    }
    private boolean requestRunning(String journey,String user,String request){
        return jdbc.queryForObject("SELECT COUNT(*) FROM storefront_web_request r JOIN storefront_journeys j ON j.id=r.journey_id WHERE r.journey_id=? AND r.request_id=? AND r.status='RUNNING' AND j.scoped_user_id=? AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6)",Integer.class,journey,request,user)==1;
    }
    public int[] remaining(String journey,String user) {
        return current(journey,user).filter(p->!TERMINAL.contains(p.status())).map(p->new int[]{Math.max(0,64-p.modelRequestsUsed()),Math.max(0,64-p.toolRoundsUsed())}).orElse(new int[]{64,64});
    }
    public void taskStarted(String user,String task,String operation,String source,int version) {
        taskStarted(user,task,operation,source,version,"");
    }
    public void taskStarted(String user,String task,String operation,String source,int version,String targetHash) {
        var scope=RecommendationPreferenceContext.current();
        if(scope==null||!user.startsWith("storefront:")||!scope.userId().equals(user)||scope.journeyId().isBlank()||scope.requestId().isBlank())return;
        transactions.executeWithoutResult(tx->{
            owned(scope.journeyId(),user);
            var prior=current(scope.journeyId(),user).orElse(null);
            var expected=binding(scope.journeyId(),user,scope.requestId()).orElse(null);
            if(expected!=null&&(prior==null||!expected.planId().equals(prior.planId())||expected.revision()!=prior.revision()))throw new IllegalStateException("Stale operation cannot submit a new image task");
            if(expected!=null){
                String phase=operationPhase(scope.journeyId(),user,scope.requestId());
                if(!"RUNNING".equals(phase)&&!("PLANNING".equals(phase)&&requestRunning(scope.journeyId(),user,scope.requestId())))throw new IllegalStateException("Completed operation cannot submit a late image task");
            }
            if(prior!=null&&!TERMINAL.contains(prior.status())&&(prior.modelRequestsUsed()>=64||prior.toolRoundsUsed()>=64||prior.iterationCount()>=32))throw new AgentRoundLimitExceededException(64);
            accept(scope.journeyId(),user,scope.requestId(),prior==null||TERMINAL.contains(prior.status())?"IMAGE_TASK":prior.goalAction(),Map.of("operation",operation,"sourceAssetId",source,"sourceVersion",version,"taskTargetHash",targetHash),false);
            binding(scope.journeyId(),user,scope.requestId()).ifPresent(b->{
            // A receipt has immutable identity; duplicate task starts never rebind it to a new goal.
            var existing=jdbc.queryForList("SELECT scoped_user_id,plan_id,revision FROM agent_plan_receipts WHERE task_id=?",task);
            if(!existing.isEmpty()) {
                var row=existing.getFirst();
                if(!user.equals(row.get("scoped_user_id"))||!b.planId().equals(row.get("plan_id"))||b.revision()!=((Number)row.get("revision")).intValue())throw new IllegalStateException("Task identity conflict");
                return;
            }
            Integer pending=jdbc.queryForObject("SELECT COUNT(*) FROM agent_plan_receipts WHERE plan_id=? AND revision=? AND status IN ('RUNNING','UNKNOWN')",Integer.class,b.planId(),b.revision());
            if(pending!=null&&pending>0)throw new IllegalStateException("Same target already has a running or unknown receipt; look it up before submitting");
            jdbc.update("INSERT INTO agent_plan_receipts(task_id,scoped_user_id,plan_id,revision,request_id,status) VALUES(?,?,?,?,?,'RUNNING')",task,user,b.planId(),b.revision(),scope.requestId());
            completeStep(scope.journeyId(),user,scope.requestId(),"confirm",json.valueToTree(Map.of("validatedRequest",scope.requestId())));
            completeStep(scope.journeyId(),user,scope.requestId(),"submit",json.valueToTree(List.of(task)));
            jdbc.update("UPDATE agent_plans SET status='WAITING_TASK' WHERE plan_id=? AND revision=?",b.planId(),b.revision());
            });
        });
    }
    public void singleTryOn(String user) {
        var s=RecommendationPreferenceContext.current();
        if(s==null||!user.startsWith("storefront:")||!s.userId().equals(user)||s.journeyId().isBlank())return;
        accept(s.journeyId(),user,s.requestId(),"IMAGE_TASK",Map.of("singleTryOn",true),false);
    }
    public void boardCommitted(String journey,String user,String request,String action,String fingerprint) {
        if("TRY_ON_SINGLE".equals(action)||fingerprint.isBlank())return;
        var p=current(journey,user).orElse(null);
        accept(journey,user,request,p==null?"SELECT_OUTFIT":p.goalAction(),Map.of("outfitFingerprint",fingerprint),false);
        binding(journey,user,request).ifPresent(b->{
            Integer unprepared=jdbc.queryForObject("SELECT COUNT(*) FROM agent_plan_steps WHERE plan_id=? AND revision=? AND step_id='prepare-anchor' AND status='PENDING'",Integer.class,b.planId(),b.revision());
            if(unprepared!=null&&unprepared>0)completeStep(journey,user,request,"prepare-anchor",json.valueToTree(Map.of("verifiedBoardInputs",fingerprint,"source","READY_BUSINESS_BOARD")));
        });
        completeStep(journey,user,request,"compose",json.valueToTree(Map.of("outfitFingerprint",fingerprint,"source","VERIFIED_WORKFLOW_TRANSITION")));
    }
    public void taskFinished(String user,String task,String state,String asset,int version) {
        if(!Set.of("SUCCEEDED","FAILED","UNKNOWN").contains(state))throw new IllegalArgumentException("Invalid receipt state");
        if("SUCCEEDED".equals(state)&&(asset==null||asset.isBlank()||version<1))throw new IllegalArgumentException("Successful receipt requires an asset");
        transactions.executeWithoutResult(tx->{
        for(String plan:jdbc.queryForList("SELECT plan_id FROM agent_plan_receipts WHERE scoped_user_id=? AND task_id=?",String.class,user,task))
            jdbc.queryForList("SELECT plan_id FROM agent_plans WHERE plan_id=? AND scoped_user_id=? FOR UPDATE",plan,user);
        int changed=jdbc.update("UPDATE agent_plan_receipts SET status=?,asset_id=?,asset_version=? WHERE scoped_user_id=? AND task_id=? AND status IN ('RUNNING','UNKNOWN')",state,asset==null?"":asset,version,user,task);
        if(changed==0)return;
        for(var row:jdbc.queryForList("SELECT plan_id,revision,request_id FROM agent_plan_receipts WHERE scoped_user_id=? AND task_id=?",user,task)) {
            String status="SUCCEEDED".equals(state)?"WAITING_USER":"RECOVERING";
            jdbc.update("UPDATE agent_plans SET status=? WHERE plan_id=? AND revision=? AND scoped_user_id=? AND status NOT IN ('CANCELLED','EXPIRED','SUPERSEDED')",status,row.get("plan_id"),row.get("revision"),user);
            if("SUCCEEDED".equals(state)) {
                var plan=jdbc.queryForList("SELECT journey_id FROM agent_plans WHERE plan_id=? AND scoped_user_id=?",String.class,row.get("plan_id"),user);
                if(!plan.isEmpty())completeStep(plan.getFirst(),user,String.valueOf(row.get("request_id")),"receipt",json.valueToTree(Map.of("taskId",task,"assetId",asset,"version",version)));
            }
            if(experiences!=null&&"FAILED".equals(state)) {
                var owned=jdbc.queryForList("SELECT journey_id FROM agent_plans WHERE plan_id=? AND scoped_user_id=?",String.class,row.get("plan_id"),user);
                if(!owned.isEmpty())current(owned.getFirst(),user).filter(p->p.planId().equals(row.get("plan_id"))).ifPresent(p->experiences.record(p.planId(),((Number)row.get("revision")).intValue(),p.goalAction(),AgentRecoveryHint.Code.RECEIPT_FAILED,p.modelRequestsUsed(),p.toolRoundsUsed()));
            }
        }
        });
    }
    public boolean allowResult(String user,String task) {
        var rows=jdbc.queryForList("SELECT p.status,p.revision,r.status AS receipt_status,r.revision AS receipt_revision FROM agent_plan_receipts r JOIN agent_plans p ON p.plan_id=r.plan_id JOIN storefront_journeys j ON j.id=p.journey_id WHERE r.task_id=? AND r.scoped_user_id=? AND j.scoped_user_id=? AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6) AND p.expires_at>CURRENT_TIMESTAMP(6)",task,user,user);
        if(rows.isEmpty())return jdbc.queryForObject("SELECT COUNT(*) FROM agent_plan_receipts WHERE task_id=?",Integer.class,task)==0;
        var row=rows.getFirst();return !Set.of("CANCELLED","EXPIRED","SUPERSEDED").contains(row.get("status"))
            &&!"CANCELLED".equals(row.get("receipt_status"))&&Objects.equals(row.get("revision"),row.get("receipt_revision"));
    }

    /** An already authorized submission owns its frozen inputs, even after another selection.
     * This permits finishing that task, never starting new work or mutating the newer plan. */
    public boolean allowInFlightTask(String user,String task) {
        return allowTaskStatus(user,task,false);
    }
    public boolean allowTaskStatus(String user,String task,boolean includeFailure) {
        Integer receipts=jdbc.queryForObject("SELECT COUNT(*) FROM agent_plan_receipts WHERE task_id=?",Integer.class,task);
        if(receipts!=null&&receipts==0)return allowResult(user,task);
        Integer count=jdbc.queryForObject("""
            SELECT COUNT(*) FROM agent_plan_receipts r JOIN agent_plans p ON p.plan_id=r.plan_id
              JOIN storefront_journeys j ON j.id=p.journey_id
            WHERE r.task_id=? AND r.scoped_user_id=? AND p.scoped_user_id=? AND j.scoped_user_id=?
              AND r.status IN ('RUNNING','UNKNOWN',?) AND p.revision>=r.revision
              AND p.status NOT IN ('CANCELLED','EXPIRED') AND j.ended_at IS NULL
              AND j.expires_at>CURRENT_TIMESTAMP(6) AND p.expires_at>CURRENT_TIMESTAMP(6)
            """,Integer.class,task,user,user,user,includeFailure?"FAILED":"UNKNOWN");
        return count!=null&&count==1;
    }
    public boolean publishTaskStatusIfOwned(String user,String task,Runnable publication) {
        return Boolean.TRUE.equals(transactions.execute(tx->{
            for(String plan:jdbc.queryForList("SELECT plan_id FROM agent_plan_receipts WHERE task_id=? AND scoped_user_id=?",String.class,task,user))
                jdbc.queryForList("SELECT plan_id FROM agent_plans WHERE plan_id=? AND scoped_user_id=? FOR UPDATE",String.class,plan,user);
            if(!allowTaskStatus(user,task,true))return false;
            publication.run();return true;
        }));
    }

    /** Completed earlier revisions are history, never evidence that the current outfit or plan completed. */
    public boolean allowCompletedResult(String user,String task,String asset,int version) {
        Integer receipts=jdbc.queryForObject("SELECT COUNT(*) FROM agent_plan_receipts WHERE task_id=?",Integer.class,task);
        if(receipts!=null&&receipts==0)return allowResult(user,task);
        Integer count=jdbc.queryForObject("""
                SELECT COUNT(*) FROM agent_plan_receipts r JOIN agent_plans p ON p.plan_id=r.plan_id
                  JOIN storefront_journeys j ON j.id=p.journey_id
                WHERE r.task_id=? AND r.scoped_user_id=? AND p.scoped_user_id=? AND j.scoped_user_id=?
                  AND r.status='SUCCEEDED' AND r.asset_id=? AND r.asset_version=?
                  AND r.asset_id<>'' AND r.asset_version>0 AND p.revision>=r.revision
                  AND p.status NOT IN ('CANCELLED','EXPIRED') AND j.ended_at IS NULL
                  AND j.expires_at>CURRENT_TIMESTAMP(6) AND p.expires_at>CURRENT_TIMESTAMP(6)
                """,Integer.class,task,user,user,user,asset,version);
        return count!=null&&count==1;
    }

    public boolean publishCompletedIfOwned(String user,String task,String asset,int version,
                                           Runnable currentPublication,Runnable earlierPublication) {
        return Boolean.TRUE.equals(transactions.execute(tx->{
            for(String journey:jdbc.queryForList("SELECT p.journey_id FROM agent_plan_receipts r JOIN agent_plans p ON p.plan_id=r.plan_id WHERE r.task_id=? AND r.scoped_user_id=?",String.class,task,user))
                jdbc.queryForList("SELECT id FROM storefront_journeys WHERE id=? AND scoped_user_id=? FOR UPDATE",String.class,journey,user);
            for(String plan:jdbc.queryForList("SELECT plan_id FROM agent_plan_receipts WHERE task_id=? AND scoped_user_id=?",String.class,task,user))
                jdbc.queryForList("SELECT plan_id FROM agent_plans WHERE plan_id=? AND scoped_user_id=? FOR UPDATE",String.class,plan,user);
            if(!allowCompletedResult(user,task,asset,version))return false;
            if(allowResult(user,task)){currentPublication.run();published(user,task);}
            else earlierPublication.run();
            return true;
        }));
    }
    /** Marks delivery only after the durable browser event was saved, never on provider success alone. */
    public void published(String user,String task) {
        if(!allowResult(user,task))return;
        for(var r:jdbc.queryForList("SELECT r.plan_id,r.revision,r.request_id,p.journey_id FROM agent_plan_receipts r JOIN agent_plans p ON p.plan_id=r.plan_id WHERE r.scoped_user_id=? AND r.task_id=? AND r.status='SUCCEEDED' AND p.revision=r.revision",user,task)) {
            completeStep(String.valueOf(r.get("journey_id")),user,String.valueOf(r.get("request_id")),"publish",json.valueToTree(Map.of("durableEventTaskId",task)));
            jdbc.update("UPDATE agent_plans SET status='COMPLETED' WHERE plan_id=? AND revision=? AND scoped_user_id=? AND status NOT IN ('CANCELLED','EXPIRED') AND NOT EXISTS (SELECT 1 FROM agent_plan_steps s WHERE s.plan_id=agent_plans.plan_id AND s.revision=agent_plans.revision AND s.status<>'SUCCEEDED')",r.get("plan_id"),r.get("revision"),user);
        }
    }
    public String export(String journey,String user,boolean todo) {
        Map<String,Object> view=context(journey,user);
        if(view.isEmpty())return "# 本次任务\n\n暂无持续计划。\n";
        StringBuilder out=new StringBuilder(todo?"# TODO\n\n":"# PLAN\n\n");
        out.append("版本：").append(view.get("revision")).append("\n状态：").append(view.get("status")).append("\n目标：").append(view.get("goalAction")).append("\n\n");
        for(var step:jdbc.queryForList("SELECT step_id,action,status FROM agent_plan_steps WHERE plan_id=? AND revision=?",view.get("planId"),view.get("revision")))
            out.append("- [").append("SUCCEEDED".equals(step.get("status"))?"x":" ").append("] ").append(step.get("action")).append("（").append(step.get("status")).append("）\n");
        return out.toString();
    }
    public void revise(String journey,String user,String request,int expectedRevision,Map<String,Object> facts) {
        transactions.executeWithoutResult(tx->{owned(journey,user);var p=current(journey,user).orElseThrow();
            if(p.revision()!=expectedRevision)throw new IllegalStateException("Plan revision conflict");
            accept(journey,user,request,p.goalAction(),facts,false);});
    }
    public void ensureExecutionBudget() {
        var s=RecommendationPreferenceContext.current();
        if(s==null||s.journeyId().isBlank()||binding(s.journeyId(),s.userId(),s.requestId()).isEmpty())return;
        if("PLANNING".equals(operationPhase(s.journeyId(),s.userId(),s.requestId())))return;
        var remaining=remaining(s.journeyId(),s.userId());
        if(remaining[0]<=0||remaining[1]<=0)throw new AgentRoundLimitExceededException(64);
    }
    public void cancel(String journey,String user,String request) {
        transactions.executeWithoutResult(tx->{owned(journey,user);
            jdbc.update("UPDATE agent_plan_receipts SET status='CANCELLED' WHERE scoped_user_id=? AND status IN ('RUNNING','UNKNOWN') AND plan_id IN (SELECT plan_id FROM agent_plans WHERE journey_id=? AND scoped_user_id=?)",user,journey,user);
            current(journey,user).ifPresent(p->{
            bind(journey,user,request,p.planId(),p.revision());
            jdbc.update("UPDATE agent_plans SET status='CANCELLED' WHERE plan_id=? AND revision=? AND scoped_user_id=?",p.planId(),p.revision(),user);
        });});
    }
    /** Uses the same retention boundary as the customer timeline/photos. */
    public void purgeJourney(String journey) {
        transactions.executeWithoutResult(tx->{
            for(String table:List.of("agent_plan_receipts","agent_plan_steps","agent_plan_revisions","agent_plan_operations"))
                jdbc.update("DELETE FROM "+table+" WHERE plan_id IN (SELECT plan_id FROM agent_plans WHERE journey_id=?)",journey);
            jdbc.update("DELETE FROM agent_plans WHERE journey_id=?",journey);
        });
    }
    public AgentRecoveryHint recovery(String journey,String user) {
        var p=current(journey,user).orElse(null);
        if(p==null)return null;
        if(TERMINAL.contains(p.status()))return p.status().equals("COMPLETED")?null:AgentRecoveryHint.forCode(AgentRecoveryHint.Code.CANCELLED,0);
        var receipts=jdbc.queryForList("SELECT status FROM agent_plan_receipts WHERE plan_id=? AND revision=? ORDER BY updated_at DESC LIMIT 1",p.planId(),p.revision());
        if(!receipts.isEmpty())return switch(String.valueOf(receipts.getFirst().get("status"))) {
            case "RUNNING" -> withExperience(p,AgentRecoveryHint.forCode(AgentRecoveryHint.Code.RECEIPT_RUNNING,0));
            case "FAILED" -> withExperience(p,AgentRecoveryHint.forCode(AgentRecoveryHint.Code.RECEIPT_FAILED,0));
            case "UNKNOWN" -> withExperience(p,AgentRecoveryHint.forCode(AgentRecoveryHint.Code.RESULT_UNKNOWN,0));
            default -> null;
        };
        if(p.modelRequestsUsed()>=64||p.toolRoundsUsed()>=64||p.iterationCount()>=32)return AgentRecoveryHint.forCode(AgentRecoveryHint.Code.BUDGET_EXHAUSTED,0);
        return "RECOVERING".equals(p.status())?withExperience(p,AgentRecoveryHint.forCode(AgentRecoveryHint.Code.RESULT_UNKNOWN,0)):null;
    }
    private AgentRecoveryHint withExperience(Plan p,AgentRecoveryHint base) {
        if(experiences==null)return base;
        var active=experiences.active(p.goalAction(),base.code());
        if(active.isEmpty())return base;
        Object configured=active.get("allowedActions");
        if(!(configured instanceof List<?> names))return base;
        var narrowed=base.allowedActions().stream().filter(a->names.contains(a.name())).toList();
        return new AgentRecoveryHint(base.code(),narrowed,base.remainingAttempts(),base.requiresUserInput(),base.message());
    }

    /** Reconcile receipts only. No model calls, provider submissions or write-tool replay. */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=5000,initialDelay=5000)
    public void reconcile() {
        for(var op:jdbc.queryForList("SELECT o.journey_id,o.scoped_user_id,o.request_id,w.request_kind,w.status,w.http_status FROM agent_plan_operations o JOIN storefront_web_request w ON w.journey_id=o.journey_id AND w.request_id=o.request_id WHERE o.state IN ('RUNNING','PLANNING') AND w.status IN ('COMPLETE','FAILED') AND w.http_status IS NOT NULL LIMIT 100"))
            checkpoint(String.valueOf(op.get("journey_id")),String.valueOf(op.get("scoped_user_id")),String.valueOf(op.get("request_id")),String.valueOf(op.get("request_kind")),String.valueOf(op.get("status")),((Number)op.get("http_status")).intValue());
        for(var row:jdbc.queryForList("SELECT r.task_id,r.scoped_user_id,t.status,t.result_asset_id,t.result_version FROM agent_plan_receipts r JOIN async_tasks t ON t.task_id=r.task_id AND t.external_user_id=r.scoped_user_id WHERE r.status='RUNNING' AND t.status IN ('SUCCEEDED','FAILED','UNKNOWN') LIMIT 100"))
            taskFinished(String.valueOf(row.get("scoped_user_id")),String.valueOf(row.get("task_id")),String.valueOf(row.get("status")),String.valueOf(row.get("result_asset_id")),((Number)row.get("result_version")).intValue());
        if(deliveryEvents!=null)for(var row:jdbc.queryForList("SELECT r.task_id,r.scoped_user_id,r.asset_id,r.asset_version FROM agent_plan_receipts r JOIN agent_plans p ON p.plan_id=r.plan_id AND p.revision=r.revision WHERE r.status='SUCCEEDED' AND p.status NOT IN ('COMPLETED','CANCELLED','EXPIRED') AND p.expires_at>CURRENT_TIMESTAMP(6) LIMIT 100")) {
            String user=String.valueOf(row.get("scoped_user_id")),task=String.valueOf(row.get("task_id"));
            publishIfCurrent(user,task,()->deliveryEvents.completedImage(user,task,String.valueOf(row.get("asset_id")),((Number)row.get("asset_version")).intValue(),"已恢复这次生成的结果图"));
        }
        expirePlans();
    }
    /** Non-locking bounded discovery, then one primary-key CAS per expired plan. A status-range
     * UPDATE took next-key locks on live plans and deadlocked unrelated active requests. */
    void expirePlans() {
        for(String id:jdbc.queryForList("SELECT plan_id FROM agent_plans WHERE expires_at<=CURRENT_TIMESTAMP(6) AND status NOT IN ('COMPLETED','CANCELLED','EXPIRED') ORDER BY expires_at,plan_id LIMIT 100",String.class)) {
            try {
                jdbc.update("UPDATE agent_plans SET status='EXPIRED' WHERE plan_id=? AND expires_at<=CURRENT_TIMESTAMP(6) AND status NOT IN ('COMPLETED','CANCELLED','EXPIRED')",id);
            } catch(org.springframework.dao.TransientDataAccessException busy) {
                org.slf4j.LoggerFactory.getLogger(AgentPlanStore.class).debug("Expired plan cleanup deferred; active write wins, plan={}",id);
            }
        }
    }
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception invalid){throw new IllegalArgumentException("Plan data invalid",invalid);}}
    private JsonNode parse(String value){try{return json.readTree(value);}catch(Exception invalid){throw new IllegalStateException("Stored plan data invalid",invalid);}}
    private static List<String> stringList(JsonNode node){List<String> values=new ArrayList<>();node.forEach(v->values.add(v.asText()));return values;}
}
