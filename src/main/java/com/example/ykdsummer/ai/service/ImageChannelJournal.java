package com.example.ykdsummer.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Durable, owner-scoped channel receipts with optimistic updates and a renewable recovery lease. */
@Service
public class ImageChannelJournal {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Map<String,Entry> memory=new ConcurrentHashMap<>();
    @Autowired public ImageChannelJournal(ObjectMapper json,ObjectProvider<JdbcTemplate> jdbc){this(json,jdbc.getIfAvailable());}
    public ImageChannelJournal(ObjectMapper json,JdbcTemplate jdbc){this.json=json;this.jdbc=jdbc;}
    public Entry create(String user,String id,Job data) {
        if(user==null||user.isBlank()||!id.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("Invalid image job owner or identity");
        if(jdbc==null){memory.putIfAbsent(id,new Entry(id,user,"RUNNING",copy(data),0,"",0));return find(user,id).orElseThrow();}
        jdbc.update("INSERT IGNORE INTO image_channel_jobs(job_id,scoped_user_id,parent_task_id,payload_json,expires_at) VALUES(?,?,?,?,?)",
            id,user,safe(data.parentTask),encode(data),new Timestamp(data.expiresAt));
        return find(user,id).orElseThrow(()->new IllegalStateException("Image job ownership mismatch"));
    }
    public Optional<Entry> find(String user,String id) {
        if(jdbc==null){var e=memory.get(id);return e!=null&&e.user().equals(user)?Optional.of(copy(e)):Optional.empty();}
        return jdbc.query("SELECT job_id,scoped_user_id,state,payload_json,revision,lease_owner,lease_until FROM image_channel_jobs WHERE job_id=? AND scoped_user_id=?",
            (rs,n)->new Entry(rs.getString(1),rs.getString(2),rs.getString(3),decode(rs.getString(4)),rs.getLong(5),rs.getString(6),rs.getTimestamp(7)==null?0:rs.getTimestamp(7).getTime()),id,user).stream().findFirst();
    }
    public Entry update(String user,String id,Consumer<Job> mutation){return update(user,id,null,mutation);}
    public Entry update(String user,String id,String state,Consumer<Job> mutation) {
        for(int i=0;i<20;i++) {
            var old=find(user,id).orElseThrow();Job next=copy(old.data());mutation.accept(next);String target=state==null?old.state():state;
            // A late channel may update its receipt, never replace the selected winner or terminal job state.
            if(Set.of("SUCCEEDED","STALE").contains(old.state())){
                target=old.state();next.winner=old.data().winner;next.resultAsset=old.data().resultAsset;next.resultVersion=old.data().resultVersion;next.review=old.data().review;
            }
            if(jdbc==null){var replacement=new Entry(id,user,target,next,old.revision()+1,old.leaseOwner(),old.leaseUntil());
                var existing=memory.get(id);if(existing!=null&&existing.revision()==old.revision()){
                    replacement=new Entry(id,user,target,next,old.revision()+1,existing.leaseOwner(),existing.leaseUntil());
                    if(memory.replace(id,existing,replacement))return copy(replacement);
                }
            }else if(jdbc.update("UPDATE image_channel_jobs SET state=?,payload_json=?,revision=revision+1 WHERE job_id=? AND scoped_user_id=? AND revision=?",target,encode(next),id,user,old.revision())==1)return find(user,id).orElseThrow();
        }
        throw new IllegalStateException("Image receipt update contention");
    }
    public boolean claim(String user,String id,String worker,long now) {
        if(jdbc!=null)return jdbc.update("UPDATE image_channel_jobs SET lease_owner=?,lease_until=? WHERE job_id=? AND scoped_user_id=? AND state IN ('RUNNING','UNKNOWN') AND expires_at>? AND (lease_until IS NULL OR lease_until<=? OR lease_owner=?)",
            worker,new Timestamp(now+60000),id,user,new Timestamp(now),new Timestamp(now),worker)==1;
        synchronized(memory){var old=memory.get(id);if(old==null||!old.user().equals(user)||!Set.of("RUNNING","UNKNOWN").contains(old.state())||old.data().expiresAt<=now||old.leaseUntil()>now&&!old.leaseOwner().equals(worker))return false;
            memory.put(id,new Entry(id,user,old.state(),old.data(),old.revision(),worker,now+60000));return true;}
    }
    public void release(String user,String id,String worker){
        if(jdbc!=null)jdbc.update("UPDATE image_channel_jobs SET lease_owner='',lease_until=NULL WHERE job_id=? AND scoped_user_id=? AND lease_owner=?",id,user,worker);
        else synchronized(memory){var e=memory.get(id);if(e!=null&&e.user().equals(user)&&e.leaseOwner().equals(worker))memory.put(id,new Entry(id,user,e.state(),e.data(),e.revision(),"",0));}
    }
    public List<Entry> recoverable(long now,int limit){
        if(jdbc==null)return memory.values().stream().filter(e->Set.of("RUNNING","UNKNOWN","SUCCEEDED").contains(e.state())&&replayable(e)&&e.leaseUntil()<=now&&e.data().expiresAt>now&&!safe(e.data().parentTask).isBlank()).limit(limit).map(this::copy).toList();
        return jdbc.query("SELECT job_id,scoped_user_id,state,payload_json,revision,lease_owner,lease_until FROM image_channel_jobs j WHERE (state IN ('RUNNING','UNKNOWN') OR state='SUCCEEDED' AND updated_at<TIMESTAMPADD(SECOND,-20,CURRENT_TIMESTAMP(6))) AND (JSON_EXTRACT(payload_json,'$.references.user') IS NOT NULL OR JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.kind'))='GENERATE') AND (state='SUCCEEDED' OR JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.tt.state')) IN ('NEW','SUBMITTING','REVIEW_PENDING') OR JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.kitty.state')) IN ('NEW','SUBMITTING','REVIEW_PENDING') OR JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.tt.state')) IN ('RUNNING','UNKNOWN') AND JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.tt.taskId'))<>'') AND EXISTS(SELECT 1 FROM async_tasks t WHERE t.task_id=j.parent_task_id AND t.external_user_id=j.scoped_user_id AND t.status IN ('RUNNING','UNKNOWN')) AND expires_at>? AND (lease_until IS NULL OR lease_until<=?) AND parent_task_id<>'' ORDER BY created_at LIMIT ?",
            (rs,n)->new Entry(rs.getString(1),rs.getString(2),rs.getString(3),decode(rs.getString(4)),rs.getLong(5),rs.getString(6),rs.getTimestamp(7)==null?0:rs.getTimestamp(7).getTime()),new Timestamp(now),new Timestamp(now),limit);
    }
    private boolean replayable(Entry e){
        var j=e.data();return (j.references!=null||j.kind.equals("GENERATE"))&&(e.state().equals("SUCCEEDED")||Set.of("NEW","SUBMITTING","REVIEW_PENDING").contains(j.tt.state)||Set.of("NEW","SUBMITTING","REVIEW_PENDING").contains(j.kitty.state)||Set.of("RUNNING","UNKNOWN").contains(j.tt.state)&&!j.tt.taskId.isBlank());
    }
    public List<Entry> expired(long now,int limit){
        if(jdbc==null)return memory.values().stream().filter(e->Set.of("RUNNING","UNKNOWN").contains(e.state())&&e.data().expiresAt<=now).limit(limit).map(this::copy).toList();
        return jdbc.query("SELECT job_id,scoped_user_id,state,payload_json,revision,lease_owner,lease_until FROM image_channel_jobs WHERE state IN ('RUNNING','UNKNOWN') AND expires_at<=? ORDER BY expires_at LIMIT ?",
            (rs,n)->new Entry(rs.getString(1),rs.getString(2),rs.getString(3),decode(rs.getString(4)),rs.getLong(5),rs.getString(6),rs.getTimestamp(7)==null?0:rs.getTimestamp(7).getTime()),new Timestamp(now),limit);
    }
    public List<Entry> losingTtReceipts(long now,int limit){
        if(jdbc==null)return memory.values().stream().filter(e->e.state().equals("SUCCEEDED")&&e.data().winner.equals("KITTY")&&!e.data().tt.taskId.isBlank()&&Set.of("RUNNING","UNKNOWN").contains(e.data().tt.state)&&e.data().expiresAt>now).limit(limit).map(this::copy).toList();
        return jdbc.query("SELECT job_id,scoped_user_id,state,payload_json,revision,lease_owner,lease_until FROM image_channel_jobs WHERE state='SUCCEEDED' AND expires_at>? AND JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.winner'))='KITTY' AND JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.tt.taskId'))<>'' AND JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.tt.state')) IN ('RUNNING','UNKNOWN') ORDER BY updated_at LIMIT ?",
            (rs,n)->new Entry(rs.getString(1),rs.getString(2),rs.getString(3),decode(rs.getString(4)),rs.getLong(5),rs.getString(6),rs.getTimestamp(7)==null?0:rs.getTimestamp(7).getTime()),new Timestamp(now),limit);
    }
    private Entry copy(Entry e){return new Entry(e.id(),e.user(),e.state(),copy(e.data()),e.revision(),e.leaseOwner(),e.leaseUntil());}
    private Job copy(Job j){return decode(encode(j));}
    private String encode(Job j){try{return json.writeValueAsString(j);}catch(Exception e){throw new IllegalStateException("Cannot persist image receipt",e);}}
    private Job decode(String s){try{return json.readValue(s,Job.class);}catch(Exception e){throw new IllegalStateException("Invalid image receipt",e);}}
    private static String safe(String v){return v==null?"":v;}
    public record Entry(String id,String user,String state,Job data,long revision,String leaseOwner,long leaseUntil) { }
    public static class Job {
        public String parentTask="",journey="",request="",kind="EDIT",prompt="",size="1024x1024",profile="",inputHash="",winner="",review="",resultAsset="";
        public int resultVersion;
        public boolean preserveFrame;
        public long createdAt,expiresAt;
        public ImageRenderScope.References references;
        public Attempt tt=new Attempt(),kitty=new Attempt();
    }
    public static class Attempt {
        public String state="NEW",model="",taskId="",receipt="",summary="",code="",resultAsset="",review="";
        public int httpStatus,resultVersion;
        public long submittedAt,elapsedMs,receivedAt,nextReviewAt;
        public boolean terminal(){return Set.of("FAILED","AUDIT_REJECTED","SUCCEEDED").contains(state);}
    }
}
