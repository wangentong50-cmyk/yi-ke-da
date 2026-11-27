package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.orchestration.AgentTurnContextHolder;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.time.Duration;
import java.time.Instant;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Owned, bounded decision snapshots; no prompts, pixels, credentials or hidden reasoning. */
@Component
@ConditionalOnProperty(prefix="app.persistence",name="enabled",havingValue="true")
public class FashionDecisionEvidenceStore {
    private static final Logger log=LoggerFactory.getLogger(FashionDecisionEvidenceStore.class);
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private com.example.ykdsummer.ai.orchestration.AgentPlanStore plans;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setPlans(com.example.ykdsummer.ai.orchestration.AgentPlanStore value){plans=value;}
    public FashionDecisionEvidenceStore(JdbcTemplate jdbc,ObjectMapper json){this.jdbc=jdbc;this.json=json;}
    public List<Map<String,Object>> unresolvedExpertRuns() {
        return jdbc.queryForList("""
            SELECT decision_id,journey_id,request_id,scoped_user_id,created_at,
              JSON_UNQUOTE(JSON_EXTRACT(snapshot_json,'$.state')) AS state,
              JSON_UNQUOTE(JSON_EXTRACT(snapshot_json,'$.inputHash')) AS input_hash
            FROM fashion_recommendation_decisions WHERE decision_kind='EXPERT_RUN'
              AND JSON_UNQUOTE(JSON_EXTRACT(snapshot_json,'$.state')) IN ('RUNNING','UNKNOWN')
            ORDER BY created_at LIMIT 100
            """);
    }
    /** Pre-call claim uses the existing operation evidence ledger, not another scheduler or task truth. */
    public boolean claimExpert(String journey,String user,String request,String runId,Object facts) {
        expertScope(journey,user,request,runId);
        try {
            return jdbc.update("""
                INSERT IGNORE INTO fashion_recommendation_decisions
                  (decision_id,journey_id,request_id,scoped_user_id,trace_id,decision_kind,elapsed_ms,result_count,snapshot_json)
                VALUES (?,?,?,?,?,'EXPERT_RUN',0,0,?)
                """,runId,journey,request,user,runId,json.writeValueAsString(facts))==1;
        }catch(Exception unavailable){log.warn("Expert journal claim unavailable, causeType={}",unavailable.getClass().getSimpleName());return false;}
    }
    public Optional<com.fasterxml.jackson.databind.JsonNode> expertSnapshot(String journey,String user,String request,String runId) {
        expertScope(journey,user,request,runId);
        try {
            var rows=jdbc.queryForList("SELECT snapshot_json FROM fashion_recommendation_decisions WHERE decision_id=? AND journey_id=? AND request_id=? AND scoped_user_id=? AND decision_kind='EXPERT_RUN'",String.class,runId,journey,request,user);
            return rows.isEmpty()?Optional.empty():Optional.of(json.readTree(rows.getFirst()));
        }catch(Exception unavailable){log.warn("Expert journal lookup unavailable, causeType={}",unavailable.getClass().getSimpleName());return Optional.empty();}
    }
    public void completeExpert(String journey,String user,String request,String runId,Object facts) {
        expertScope(journey,user,request,runId);
        try {
            jdbc.update("UPDATE fashion_recommendation_decisions SET snapshot_json=? WHERE decision_id=? AND journey_id=? AND request_id=? AND scoped_user_id=? AND decision_kind='EXPERT_RUN' AND JSON_UNQUOTE(JSON_EXTRACT(snapshot_json,'$.state'))='RUNNING'",
                json.writeValueAsString(facts),runId,journey,request,user);
        }catch(Exception unavailable){log.warn("Expert journal completion unavailable, causeType={}",unavailable.getClass().getSimpleName());}
    }
    private void expertScope(String journey,String user,String request,String runId) {
        var scope=RecommendationPreferenceContext.current();
        if(scope==null||!scope.journeyId().equals(journey)||!scope.userId().equals(user)||!scope.requestId().equals(request)
                ||!runId.matches("[a-f0-9-]{36}"))throw new IllegalArgumentException("Expert journal scope mismatch");
    }
    /** Operator-only reconciliation. No provider replay or customer/model entry point. */
    public boolean resolveExpert(String journey,String user,String request,String runId,String inputHash,
            String operator,String reason,String externalEvidenceRef) {
        if (runId==null || inputHash==null || !runId.matches("[a-f0-9-]{36}") || !inputHash.matches("[a-f0-9]{64}")
                || operator == null || operator.isBlank() || operator.length()>128
                || reason == null || reason.isBlank() || reason.length()>500
                || externalEvidenceRef == null || externalEvidenceRef.isBlank() || externalEvidenceRef.length()>240)
            throw new IllegalArgumentException("Reconciliation requires scope, operator and external evidence");
        try {
            String closure=json.writeValueAsString(Map.of("operator",operator,"reason",reason,
                "externalEvidenceRef",externalEvidenceRef,"resolvedAt",Instant.now().toString(),"replayPermitted",false));
            return jdbc.update("""
                UPDATE fashion_recommendation_decisions
                SET snapshot_json=JSON_SET(snapshot_json,'$.state','RESOLVED','$.reconciliation',CAST(? AS JSON))
                WHERE decision_id=? AND journey_id=? AND scoped_user_id=? AND request_id=? AND decision_kind='EXPERT_RUN'
                  AND JSON_UNQUOTE(JSON_EXTRACT(snapshot_json,'$.inputHash'))=?
                  AND JSON_UNQUOTE(JSON_EXTRACT(snapshot_json,'$.state')) IN ('RUNNING','UNKNOWN')
                """,closure,runId,journey,user,request,inputHash)==1;
        } catch(Exception unavailable){log.warn("Expert reconciliation unavailable, causeType={}",unavailable.getClass().getSimpleName());return false;}
    }
    public void record(String kind,Object snapshot,long elapsed,int count) {
        var scope=RecommendationPreferenceContext.current();
        if(scope==null||scope.requestId()==null||scope.requestId().isBlank()) return;
        // Planning is a control boundary. A failed bind must stop before provider/tool side effects.
        if(plans!=null&&Set.of("GUIDE_CONSTRAINTS","ORCHESTRATION").contains(kind))plans.observe(kind,json.valueToTree(snapshot));
        String trace=AgentTurnContextHolder.current().map(c->c.traceId()).orElse(scope.requestId());
        try {
            String payload=json.writeValueAsString(snapshot);
            if(payload.length()>250_000) throw new IllegalArgumentException("Audit snapshot exceeds budget");
            jdbc.update("""
                INSERT INTO fashion_recommendation_decisions
                  (decision_id,journey_id,request_id,scoped_user_id,trace_id,decision_kind,elapsed_ms,result_count,snapshot_json)
                VALUES (?,?,?,?,?,?,?,?,?)
                """,UUID.randomUUID().toString(),scope.journeyId(),scope.requestId(),scope.userId(),trace,kind,
                    Math.max(0,elapsed),Math.max(0,count),payload);
            if(plans!=null&&!Set.of("GUIDE_CONSTRAINTS","ORCHESTRATION").contains(kind))plans.observe(kind,json.valueToTree(snapshot));
        } catch(RuntimeException failure) {
            // Audit degradation must be visible, but cannot turn a successful user operation into a duplicate retry.
            log.warn("Recommendation evidence write failed, kind={}, causeType={}",kind,failure.getClass().getSimpleName());
        } catch(Exception invalid) {log.warn("Recommendation evidence serialization failed, kind={}",kind);}
    }
    public void retrieval(FashionDatasetSearchResult result,List<com.example.ykdsummer.fashion.domain.FashionUserPreference> prefs,long elapsed) {
        Map<String,Object> snapshot=new LinkedHashMap<>();
        snapshot.put("contractVersion","recommendation-v2");snapshot.put("rankingVersion","scoped-fit-direction-v2");
        snapshot.put("criteria",result.criteriaSummary());snapshot.put("semanticAvailable",result.semanticAvailable());
        snapshot.put("semanticHits",result.semanticHits());snapshot.put("structuredPoolHits",result.structuredPoolHits());
        snapshot.put("structuredScans",result.structuredScans());snapshot.put("structuredBudgetLimited",result.structuredBudgetLimited());
        snapshot.put("hardMatched",result.hardMatched());snapshot.put("relaxations",result.appliedRelaxations());
        snapshot.put("conflicts",result.conflicts());
        snapshot.put("selected",result.candidates().stream().map(c->c.candidateCode()).toList());
        var selected=new HashSet<>(result.candidates().stream().map(c->c.candidateCode()).toList());
        snapshot.put("candidates",result.retrievalEvidence().stream()
            .sorted(Comparator.comparing(e->!selected.contains(e.candidateCode()))).limit(200).toList());
        snapshot.put("preferences",prefs.stream().limit(100).map(p->Map.of("id",p.preferenceId(),"scopeType",p.scopeType(),
            "scopeCode",p.scopeCode(),"dimension",p.dimensionCode(),"value",p.valueCode(),"polarity",p.polarity())).toList());
        record("RETRIEVAL",snapshot,elapsed,result.candidates().size());
    }
    /** Untrusted browser observation, deduplicated and separate from authoritative business success. */
    public boolean presentation(String journey,String user,String request,String state,int count,String version){
        if(request==null||state==null||!request.matches("[A-Za-z0-9_-]{1,64}")||!Set.of("RENDERED","RENDER_FAILED").contains(state)||count<0||count>100||version==null||!version.matches("[A-Za-z0-9_-]{1,48}"))throw new IllegalArgumentException("Invalid presentation report");
        var owned=jdbc.queryForList("SELECT r.status FROM storefront_web_request r JOIN storefront_journeys j ON j.id=r.journey_id WHERE r.journey_id=? AND r.request_id=? AND j.scoped_user_id=?",journey,request,user);
        if(owned.isEmpty())return false;
        String id=UUID.nameUUIDFromBytes((journey+":"+request+":"+state+":"+version).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        try{return jdbc.update("INSERT IGNORE INTO fashion_recommendation_decisions(decision_id,journey_id,request_id,scoped_user_id,trace_id,decision_kind,elapsed_ms,result_count,snapshot_json) VALUES(?,?,?,?,?,'CLIENT_PRESENTATION',0,?,?)",id,journey,request,user,request,count,
            json.writeValueAsString(Map.of("state",state,"cardCount",count,"clientVersion",version,"browserReported",true,"authoritativeBusinessResult",false)))>0;}
        catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalStateException(invalid);}
    }
    public List<Map<String,Object>> forRequest(String journey,String user,String request) {
        if(request==null||!request.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException("Invalid request reference");
        return jdbc.query("""
            SELECT decision_id,trace_id,decision_kind,elapsed_ms,result_count,snapshot_json,created_at
            FROM fashion_recommendation_decisions WHERE journey_id=? AND scoped_user_id=? AND request_id=?
            ORDER BY created_at,decision_id LIMIT 150
            """,(rs,n)->{
                Map<String,Object> row=new LinkedHashMap<>();
                row.put("decisionId",rs.getString(1));row.put("traceId",rs.getString(2));row.put("kind",rs.getString(3));
                row.put("elapsedMs",rs.getLong(4));row.put("resultCount",rs.getInt(5));row.put("createdAt",rs.getTimestamp(7).toInstant());
                try{row.put("snapshot",json.readTree(rs.getString(6)));}catch(Exception invalid){row.put("snapshotUnavailable",true);}
                return row;
            },journey,user,request);
    }
    public void bindTask(String user,String taskId,String operation,String source,int version,long generation){
        var scope=RecommendationPreferenceContext.current();
        if(scope==null||!scope.userId().equals(user)||scope.requestId().isBlank())return;
        try {
            jdbc.update("INSERT IGNORE INTO fashion_task_decision_bindings(task_id,scoped_user_id,journey_id,request_id) VALUES (?,?,?,?)",taskId,user,scope.journeyId(),scope.requestId());
            record("TASK_START",Map.of("taskId",taskId,"operation",operation,"sourceAssetId",source,"sourceVersion",version,"generation",generation,"originRequestId",scope.requestId(),"journeyId",scope.journeyId(),"parentTraceId",com.example.ykdsummer.ai.orchestration.AgentTurnContextHolder.current().map(t->t.traceId()).orElse(scope.requestId())),0,0);
        }catch(RuntimeException unavailable){log.warn("Task decision binding unavailable, causeType={}",unavailable.getClass().getSimpleName());}
    }
    public void taskEnd(String user,String taskId,String state,String result,int version){
        try {
            var bindings=jdbc.query("SELECT journey_id,request_id,started_at FROM fashion_task_decision_bindings WHERE task_id=? AND scoped_user_id=?",
                (rs,n)->Map.of("journey",rs.getString(1),"request",rs.getString(2),"started",rs.getTimestamp(3).toInstant()),taskId,user);
            if(bindings.isEmpty()){log.warn("Task terminal missing original request binding task={} state={}",taskId,state);return;}
            int changed=jdbc.update("UPDATE fashion_task_decision_bindings SET terminal_at=CURRENT_TIMESTAMP WHERE task_id=? AND scoped_user_id=? AND terminal_at IS NULL",taskId,user);
            if(changed!=1)return;
            var b=bindings.getFirst();
            try(var scope=RecommendationPreferenceContext.open(user,(String)b.get("journey"),(String)b.get("request"))){
                record("TASK_END",Map.of("taskId",taskId,"state",state,"resultAssetId",result,"resultVersion",version,"originRequestId",b.get("request"),"journeyId",b.get("journey")),
                    Duration.between((Instant)b.get("started"),Instant.now()).toMillis(),"SUCCEEDED".equals(state)?1:0);
            }
        }catch(RuntimeException unavailable){log.warn("Task terminal evidence unavailable, causeType={}",unavailable.getClass().getSimpleName());}
    }
    /** Restore the original server-owned scope on a scheduler after restart. Missing binding is not guessed. */
    public RecommendationPreferenceContext restoreTaskScope(String user,String taskId){
        var bindings=jdbc.query("SELECT journey_id,request_id FROM fashion_task_decision_bindings WHERE task_id=? AND scoped_user_id=?",
            (rs,n)->new RecommendationPreferenceContext.Scope(user,rs.getString(1),rs.getString(2)),taskId,user);
        if(bindings.isEmpty())throw new IllegalStateException("Paid task has no durable journey binding");
        return RecommendationPreferenceContext.restore(bindings.getFirst());
    }
    @Scheduled(fixedDelayString="${app.fashion.audit.cleanup-interval:86400000}")
    public void cleanup(){
        var cutoff=java.sql.Timestamp.from(Instant.now().minus(Duration.ofDays(30)));
        jdbc.update("""
            DELETE FROM fashion_recommendation_decisions WHERE created_at<?
              AND (decision_kind<>'EXPERT_RUN' OR JSON_UNQUOTE(JSON_EXTRACT(snapshot_json,'$.state')) IN ('COMPLETE','RESOLVED'))
            LIMIT 1000
            """,cutoff);
        jdbc.update("DELETE FROM fashion_task_decision_bindings WHERE started_at<? AND terminal_at IS NOT NULL LIMIT 1000",cutoff);
    }
}
