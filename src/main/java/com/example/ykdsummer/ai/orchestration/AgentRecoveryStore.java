package com.example.ykdsummer.ai.orchestration;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** Durable counters fence queue redelivery: a restart never refunds a correction. */
@Service
@ConditionalOnProperty(name="app.persistence.enabled",havingValue="true")
public class AgentRecoveryStore {
    private final JdbcTemplate jdbc;private final ObjectMapper json;private final TransactionTemplate tx;
    public AgentRecoveryStore(JdbcTemplate jdbc,ObjectMapper json,PlatformTransactionManager manager){this.jdbc=jdbc;this.json=json;tx=new TransactionTemplate(manager);}
    private void begin(String journey,String user,String request){jdbc.update("INSERT IGNORE INTO agent_request_recovery(journey_id,scoped_user_id,request_id,deadline_at) SELECT id,scoped_user_id,?,DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 150 SECOND) FROM storefront_journeys WHERE id=? AND scoped_user_id=? AND ended_at IS NULL AND expires_at>CURRENT_TIMESTAMP(6)",request,journey,user);}
    public void attach(AgentExecutionBudget budget,String journey,String user,String request,java.util.function.Predicate<String> parent){
        request=recoveryRoot(journey,user,request);
        final String recoveryRequest=request;
        begin(journey,user,request);
        var rows=jdbc.queryForList("SELECT * FROM agent_request_recovery WHERE journey_id=? AND scoped_user_id=? AND request_id=?",journey,user,request);
        if(rows.isEmpty()){budget.limitDeadline(java.time.Instant.EPOCH);return;}
        var r=rows.getFirst();var seen=new LinkedHashSet<String>();try{json.readTree(r.get("fingerprints_json").toString()).forEach(v->seen.add(v.asText()));}catch(Exception invalid){throw new IllegalStateException("Invalid recovery checkpoint",invalid);}
        budget.limitDeadline(((java.sql.Timestamp)r.get("deadline_at")).toInstant());
        budget.restoreRecovery(((Number)r.get("model_calls")).intValue(),((Number)r.get("tool_rounds")).intValue(),((Number)r.get("repair_count")).intValue(),((Number)r.get("replan_count")).intValue(),seen);
        budget.onReservation(kind->Boolean.TRUE.equals(tx.execute(status->{
            if(!reserveWork(journey,user,recoveryRequest,kind))return false;
            if(parent.test(kind))return true;
            status.setRollbackOnly();return false;
        })));
        budget.onRecoveryReservation((kind,signature)->reserve(journey,user,recoveryRequest,kind,signature));
    }
    /** A user retry may resume work, but does not refund the original model/correction budget. */
    private String recoveryRoot(String journey,String user,String request){
        var roots=jdbc.query("SELECT JSON_UNQUOTE(JSON_EXTRACT(f.progress_json,'$.internalPlanningRetryRoot')) FROM storefront_web_request current_request JOIN storefront_journeys j ON j.id=current_request.journey_id JOIN storefront_web_request f ON f.journey_id=current_request.journey_id AND f.request_id=SUBSTRING(JSON_UNQUOTE(JSON_EXTRACT(current_request.payload_json,'$.actionId')),15) WHERE current_request.journey_id=? AND current_request.request_id=? AND j.scoped_user_id=? AND JSON_UNQUOTE(JSON_EXTRACT(current_request.payload_json,'$.actionId')) LIKE 'MESSAGE_RETRY|%' AND f.status='COMPLETE' AND JSON_EXTRACT(f.progress_json,'$.internalPlanningRetry')=TRUE",(rs,n)->rs.getString(1),journey,request,user);
        return roots.isEmpty()||roots.getFirst()==null||roots.getFirst().isBlank()?request:roots.getFirst();
    }
    private boolean reserveWork(String journey,String user,String request,String kind){
        String column=switch(kind){case "MODEL"->"model_calls";case "TOOL"->"tool_rounds";default->throw new IllegalArgumentException("Invalid budget kind");};
        return jdbc.update("UPDATE agent_request_recovery r SET "+column+"="+column+"+1 WHERE journey_id=? AND scoped_user_id=? AND request_id=? AND "+column+"<8 AND deadline_at>CURRENT_TIMESTAMP(6) AND EXISTS(SELECT 1 FROM storefront_journeys j WHERE j.id=r.journey_id AND j.scoped_user_id=r.scoped_user_id AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6))",journey,user,request)==1;
    }
    public boolean reserve(String journey,String user,String request,String kind,String fingerprint){
        return Boolean.TRUE.equals(tx.execute(status->{
            begin(journey,user,request);
            var rows=jdbc.queryForList("SELECT repair_count,replan_count,fingerprints_json FROM agent_request_recovery r WHERE journey_id=? AND scoped_user_id=? AND request_id=? AND deadline_at>CURRENT_TIMESTAMP(6) AND EXISTS(SELECT 1 FROM storefront_journeys j WHERE j.id=r.journey_id AND j.scoped_user_id=r.scoped_user_id AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6)) FOR UPDATE",journey,user,request);
            if(rows.isEmpty())return false;var r=rows.getFirst();var seen=new LinkedHashSet<String>();
            try{json.readTree(r.get("fingerprints_json").toString()).forEach(v->seen.add(v.asText()));}catch(Exception invalid){return false;}
            if(((Number)r.get("repair_count")).intValue()>=3||"REPLAN".equals(kind)&&((Number)r.get("replan_count")).intValue()>=1||!seen.add(fingerprint))return false;
            try{return jdbc.update("UPDATE agent_request_recovery SET repair_count=repair_count+1,replan_count=replan_count+?,fingerprints_json=? WHERE journey_id=? AND scoped_user_id=? AND request_id=?","REPLAN".equals(kind)?1:0,json.writeValueAsString(seen),journey,user,request)==1;}catch(Exception invalid){throw new IllegalStateException(invalid);}
        }));
    }
}
