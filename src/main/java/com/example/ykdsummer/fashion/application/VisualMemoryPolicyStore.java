package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionUserPreference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.transaction.annotation.Transactional;

@Repository
@ConditionalOnProperty(prefix="app.persistence",name="enabled",havingValue="true")
public class VisualMemoryPolicyStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    public VisualMemoryPolicyStore(JdbcTemplate jdbc,ObjectMapper json){this.jdbc=jdbc;this.json=json;}
    public record Policy(String status,List<String> exceptions) {
        public Policy { exceptions=exceptions==null?List.of():List.copyOf(exceptions); }
    }
    public Policy policy(String user,String key) {
        return jdbc.query("SELECT status,exceptions_json FROM fashion_visual_memory_state WHERE scoped_user_id=? AND preference_key=?",
                (rs,n)->new Policy(rs.getString(1),readList(rs.getString(2))),user,key).stream().findFirst()
                .orElse(new Policy("EXCLUDE",List.of()));
    }
    public List<FashionUserPreference> effective(String user,List<FashionUserPreference> prefs,String occasion) {
        var policies=new HashMap<String,Policy>();
        jdbc.query("SELECT preference_key,status,exceptions_json FROM fashion_visual_memory_state WHERE scoped_user_id=?",
                rs->{policies.put(rs.getString(1),new Policy(rs.getString(2),readList(rs.getString(3))));},user);
        var result=new ArrayList<FashionUserPreference>();
        for(var p:prefs) {
            var state=policies.get(VisualRecommendationContext.key(p));
            if(state==null){result.add(p);continue;}
            if("SUPERSEDED".equals(state.status()) || (!occasion.isBlank() && state.exceptions().contains(occasion))) continue;
            if("SOFT".equals(state.status())) p=new FashionUserPreference(p.appUserId(),p.dimensionCode(),p.valueCode(),p.polarity(),
                    p.weight(),p.confidence(),"SOFT_NEGATIVE",p.lastEvidence(),p.createdAt(),p.updatedAt(),p.scopeType(),p.scopeCode(),p.preferenceId());
            result.add(p);
        }
        return List.copyOf(result);
    }
    @Transactional
    public void transition(String user,String journey,String request,String key,String type,String occasion,String evidence) {
        if(!Set.of("SOFT","SCENARIO","SUPERSEDED","EXCLUDE").contains(type)) throw new IllegalArgumentException("无效记忆变更");
        // The journey lease serializes writes. The event makes retries idempotent.
        var old=locked(user,key);
        var exceptions=new LinkedHashSet<>(old.exceptions());
        if("SCENARIO".equals(type)) {
            if(occasion==null||occasion.isBlank()||occasion.length()>60) throw new IllegalArgumentException("缺少明确场景");
            exceptions.add(occasion);
        }
        var next=new Policy("SCENARIO".equals(type)?old.status():type,List.copyOf(exceptions));
        int added=jdbc.update("INSERT IGNORE INTO fashion_visual_memory_events(journey_id,request_id,scoped_user_id,preference_key,previous_json,next_json,evidence_text) VALUES(?,?,?,?,?,?,?)",
                journey,request,user,key,encode(old),encode(next),evidence);
        if(added==0)return;
        jdbc.update("INSERT INTO fashion_visual_memory_state(scoped_user_id,preference_key,status,exceptions_json) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE status=VALUES(status),exceptions_json=VALUES(exceptions_json)",user,key,next.status(),encode(next.exceptions()));
    }
    public void reset(String user,FashionUserPreference p) {
        jdbc.update("DELETE FROM fashion_visual_memory_state WHERE scoped_user_id=? AND preference_key=?",user,VisualRecommendationContext.key(p));
    }
    public List<Map<String,Object>> events(String user) {
        return jdbc.query("SELECT id,preference_key,next_json,created_at FROM fashion_visual_memory_events WHERE scoped_user_id=? ORDER BY id DESC LIMIT 20",
            (rs,n)->Map.<String,Object>of("id",rs.getLong(1),"key",rs.getString(2),"change",rs.getString(3),"createdAt",rs.getTimestamp(4).toInstant().toString()),user);
    }
    @Transactional
    public void revert(String user,long id,String journey,String request) {
        Integer replay=jdbc.queryForObject("SELECT COUNT(*) FROM fashion_visual_memory_events WHERE scoped_user_id=? AND journey_id=? AND request_id=? AND evidence_text=?",Integer.class,user,journey,request,"用户撤回记忆变更 "+id);
        if(replay!=null&&replay>0)return;
        var rows=jdbc.query("SELECT preference_key,previous_json,next_json FROM fashion_visual_memory_events WHERE id=? AND scoped_user_id=? FOR UPDATE",
                (rs,n)->new String[]{rs.getString(1),rs.getString(2),rs.getString(3)},id,user);
        if(rows.isEmpty())throw new IllegalArgumentException("这条变更不属于你的账号");
        var row=rows.getFirst();
        Policy expected,previous;
        try{expected=json.readValue(row[2],Policy.class);previous=json.readValue(row[1],Policy.class);}catch(Exception e){throw new IllegalStateException(e);}
        if(!locked(user,row[0]).equals(expected))throw new IllegalArgumentException("这条偏好已有较新的修改，请先查看当前偏好");
        int added=jdbc.update("INSERT IGNORE INTO fashion_visual_memory_events(journey_id,request_id,scoped_user_id,preference_key,previous_json,next_json,evidence_text) VALUES(?,?,?,?,?,?,?)",
                journey,request,user,row[0],encode(expected),encode(previous),"用户撤回记忆变更 "+id);
        if(added==0)return;
        jdbc.update("INSERT INTO fashion_visual_memory_state(scoped_user_id,preference_key,status,exceptions_json) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE status=VALUES(status),exceptions_json=VALUES(exceptions_json)",user,row[0],previous.status(),encode(previous.exceptions()));
    }
    private Policy locked(String user,String key) {
        jdbc.update("INSERT IGNORE INTO fashion_visual_memory_state(scoped_user_id,preference_key,status,exceptions_json) VALUES(?,?,'EXCLUDE','[]')",user,key);
        return jdbc.query("SELECT status,exceptions_json FROM fashion_visual_memory_state WHERE scoped_user_id=? AND preference_key=? FOR UPDATE",
                (rs,n)->new Policy(rs.getString(1),readList(rs.getString(2))),user,key).getFirst();
    }
    private List<String> readList(String value){try{return json.readValue(value,json.getTypeFactory().constructCollectionType(List.class,String.class));}catch(Exception e){throw new IllegalStateException("Invalid memory policy",e);}}
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException(e);}}
}
