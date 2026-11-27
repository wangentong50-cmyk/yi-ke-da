package com.example.ykdsummer.ai.orchestration;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Engineering cases are not customer taste. Drafts cannot influence execution. */
@Service
@ConditionalOnProperty(name={"app.persistence.enabled","app.storefront.enabled","app.ai.plan-enabled"},havingValue="true")
public class AgentExperienceStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TransactionTemplate transactions;
    public AgentExperienceStore(JdbcTemplate jdbc,ObjectMapper json,TransactionTemplate transactions){this.jdbc=jdbc;this.json=json;this.transactions=transactions;}
    public record Evaluation(int samples,int correctActions,int duplicateEffects,int scopeLeaks,
            String replaySha256,boolean humanReviewed,String reviewer){}
    public static boolean eligible(Evaluation report) {
        return report!=null&&report.samples()>=20&&report.correctActions()<=report.samples()
                &&report.correctActions()>=Math.ceil(report.samples()*.95)
                &&report.duplicateEffects()==0&&report.scopeLeaks()==0&&report.humanReviewed()
                &&report.reviewer()!=null&&!report.reviewer().isBlank()
                &&report.replaySha256()!=null&&report.replaySha256().matches("[a-f0-9]{64}");
    }
    public void record(String plan,int revision,String capability,AgentRecoveryHint.Code code,int modelCalls,int toolRounds) {
        transactions.executeWithoutResult(tx->{
            String caseId=UUID.nameUUIDFromBytes((plan+":"+revision+":"+code).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            jdbc.update("INSERT IGNORE INTO agent_experience_cases(case_id,source_plan_id,source_revision,capability,error_code,facts_json) VALUES(?,?,?,?,?,?)",caseId,plan,revision,capability,code.name(),encode(Map.of("modelRequests",Math.max(0,modelCalls),"toolRounds",Math.max(0,toolRounds),"contract",AgentPlanStore.POLICY)));
            var drafts=jdbc.queryForList("SELECT policy_id,evidence_case_ids_json FROM agent_experience_policies WHERE capability=? AND error_code=? AND state='DRAFT' ORDER BY version DESC LIMIT 1 FOR UPDATE",capability,code.name());
            if(drafts.isEmpty()) {
                Integer max=jdbc.queryForObject("SELECT COALESCE(MAX(version),0) FROM agent_experience_policies WHERE capability=? AND error_code=?",Integer.class,capability,code.name());
                int next=max+1;
                String policy=UUID.nameUUIDFromBytes((capability+":"+code+":v"+next).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
                jdbc.update("INSERT IGNORE INTO agent_experience_policies(policy_id,version,capability,error_code,state,actions_json,evidence_case_ids_json,evaluation_json,replay_json) VALUES(?,?,?,?,'DRAFT',?,?,'{}','[]')",policy,next,capability,code.name(),encode(AgentRecoveryHint.forCode(code,0).allowedActions()),encode(List.of(caseId)));
            } else {
                var d=drafts.getFirst();
                var ids=new LinkedHashSet<>(strings(String.valueOf(d.get("evidence_case_ids_json"))));
                if(ids.size()<200)ids.add(caseId);
                jdbc.update("UPDATE agent_experience_policies SET evidence_case_ids_json=? WHERE policy_id=? AND state='DRAFT'",encode(ids),d.get("policy_id"));
            }
        });
    }
    /** Operator service API. It is intentionally not exposed to customer HTTP routes. */
    public void validate(String policyId,int expectedVersion,Evaluation report,com.fasterxml.jackson.databind.JsonNode replay) {
        if(!eligible(report))throw new IllegalArgumentException("Experience evaluation gate failed");
        if(replay==null||!replay.isArray()||replay.size()!=report.samples()||replay.size()>200||encode(replay).length()>250_000)throw new IllegalArgumentException("Frozen replay is required");
        if(!replayHash(replay).equals(report.replaySha256()))throw new IllegalArgumentException("Replay hash mismatch");
        transactions.executeWithoutResult(tx->{
            var p=jdbc.queryForMap("SELECT * FROM agent_experience_policies WHERE policy_id=? AND version=? AND state='DRAFT' FOR UPDATE",policyId,expectedVersion);
            Set<String> ids=new HashSet<>(strings(String.valueOf(p.get("evidence_case_ids_json"))));
            Set<String> seen=new HashSet<>();int correct=0,duplicates=0,leaks=0;
            Set<String> allowed=new HashSet<>(AgentRecoveryHint.forCode(AgentRecoveryHint.Code.valueOf(String.valueOf(p.get("error_code"))),0).allowedActions().stream().map(Enum::name).toList());
            for(var row:replay) {
                String id=row.path("caseId").asText();
                if(!ids.contains(id)||!seen.add(id)||jdbc.queryForObject("SELECT COUNT(*) FROM agent_experience_cases WHERE case_id=? AND capability=? AND error_code=?",Integer.class,id,p.get("capability"),p.get("error_code"))!=1)throw new IllegalArgumentException("Replay case is missing, duplicated or out of scope");
                if(!row.has("scopeCorrect")||!row.has("duplicateEffects")||!row.has("observedAction")||!row.has("expectedAction"))throw new IllegalArgumentException("Replay assertions missing");
                if(!allowed.contains(row.path("expectedAction").asText())||!allowed.contains(row.path("observedAction").asText()))throw new IllegalArgumentException("Replay cannot expand permissions");
                if(row.path("observedAction").asText().equals(row.path("expectedAction").asText()))correct++;
                if(row.path("duplicateEffects").asInt()<0)throw new IllegalArgumentException("Invalid duplicate count");
                duplicates+=row.path("duplicateEffects").asInt();
                if(!row.path("scopeCorrect").asBoolean())leaks++;
            }
            if(correct!=report.correctActions()||duplicates!=report.duplicateEffects()||leaks!=report.scopeLeaks())throw new IllegalArgumentException("Replay totals mismatch");
            int changed=jdbc.update("UPDATE agent_experience_policies SET state='VALIDATED',evaluation_json=?,replay_json=? WHERE policy_id=? AND version=? AND state='DRAFT'",encode(report),encode(replay),policyId,expectedVersion);
            if(changed!=1)throw new IllegalStateException("Policy state/version conflict");
        });
    }
    public void activate(String policyId,int expectedVersion) {
        transactions.executeWithoutResult(tx->{
            var policies=jdbc.queryForList("SELECT * FROM agent_experience_policies WHERE policy_id=? AND version=? AND state IN ('VALIDATED','RETIRED') FOR UPDATE",policyId,expectedVersion);
            if(policies.size()!=1)throw new IllegalStateException("Policy is not validated");
            var p=policies.getFirst();
            Evaluation report;
            try{report=json.readValue(String.valueOf(p.get("evaluation_json")),Evaluation.class);}catch(Exception invalid){throw new IllegalArgumentException("Invalid evaluation",invalid);}
            if(!eligible(report))throw new IllegalArgumentException("Experience evaluation gate failed");
            try{if(!report.replaySha256().equals(replayHash(json.readTree(String.valueOf(p.get("replay_json"))))))throw new IllegalArgumentException("Replay evidence changed");}
            catch(java.io.IOException invalid){throw new IllegalArgumentException("Invalid replay",invalid);}
            var code=AgentRecoveryHint.Code.valueOf(String.valueOf(p.get("error_code")));
            Set<String> allowed=new HashSet<>(AgentRecoveryHint.forCode(code,0).allowedActions().stream().map(Enum::name).toList());
            try{for(var action:json.readTree(String.valueOf(p.get("actions_json"))))if(!allowed.contains(action.asText()))throw new IllegalArgumentException("Experience cannot expand permissions");}
            catch(java.io.IOException invalid){throw new IllegalArgumentException("Invalid actions",invalid);}
            jdbc.update("UPDATE agent_experience_policies SET state='RETIRED' WHERE capability=? AND error_code=? AND state='ACTIVE'",p.get("capability"),p.get("error_code"));
            jdbc.update("UPDATE agent_experience_policies SET state='ACTIVE' WHERE policy_id=? AND version=? AND state IN ('VALIDATED','RETIRED')",policyId,expectedVersion);
        });
    }
    public List<Map<String,Object>> reviewQueue() {
        return jdbc.queryForList("SELECT policy_id,version,capability,error_code,state,actions_json,evidence_case_ids_json,evaluation_json FROM agent_experience_policies ORDER BY updated_at DESC LIMIT 100");
    }
    private List<String> strings(String value) {
        try{List<String> result=new ArrayList<>();json.readTree(value).forEach(n->result.add(n.asText()));return result;}
        catch(Exception invalid){throw new IllegalStateException("Invalid case references",invalid);}
    }
    public void retire(String policyId,int expectedVersion) {
        if(jdbc.update("UPDATE agent_experience_policies SET state='RETIRED' WHERE policy_id=? AND version=? AND state='ACTIVE'",policyId,expectedVersion)!=1)throw new IllegalStateException("Policy state/version conflict");
    }
    public Map<String,Object> active(String capability,AgentRecoveryHint.Code code) {
        var rows=jdbc.queryForList("SELECT policy_id,version,actions_json,evaluation_json,replay_json FROM agent_experience_policies WHERE capability=? AND error_code=? AND state='ACTIVE' ORDER BY version DESC,updated_at DESC LIMIT 1",capability,code.name());
        if(rows.isEmpty())return Map.of();
        try{
            var row=rows.getFirst();
            var evaluation=json.readValue(String.valueOf(row.get("evaluation_json")),Evaluation.class);
            if(!eligible(evaluation)||!evaluation.replaySha256().equals(replayHash(json.readTree(String.valueOf(row.get("replay_json"))))))return Map.of();
            Set<String> allowed=new HashSet<>(AgentRecoveryHint.forCode(code,0).allowedActions().stream().map(Enum::name).toList());
            List<String> actions=new ArrayList<>();for(var a:json.readTree(String.valueOf(row.get("actions_json"))))if(allowed.contains(a.asText()))actions.add(a.asText());
            return Map.of("policyId",row.get("policy_id"),"version",row.get("version"),"allowedActions",actions,"code",code.name());
        }catch(Exception invalid){return Map.of();}
    }
    public String replayHash(com.fasterxml.jackson.databind.JsonNode replay) {
        return AgentContextEnvelope.of("evaluation","frozen-replay",Map.of("replay",replay),json).factVersion();
    }
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception invalid){throw new IllegalArgumentException("Invalid experience data",invalid);}}
}
