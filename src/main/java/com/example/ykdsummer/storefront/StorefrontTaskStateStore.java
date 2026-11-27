package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/** The single publisher of confirmed execution revisions. Legacy rows remain input/UI projections. */
@Service
@ConditionalOnProperty(name="app.persistence.enabled",havingValue="true")
public class StorefrontTaskStateStore {
    private final JdbcTemplate jdbc;private final ObjectMapper json;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private ColorPolicyStore colorPolicies;
    public StorefrontTaskStateStore(JdbcTemplate jdbc,ObjectMapper json){this.jdbc=jdbc;this.json=json;}
    @Transactional
    public FashionTaskSnapshot commit(String user,String journey,String request,Map<String,Object> query,EffectiveColorPolicy colors,
            GarmentTaskContract task,Set<String> overrides){
        return commit(user,journey,request,query,colors,task,overrides,task==null?null:task.conditions());
    }
    @Transactional
    public FashionTaskSnapshot commit(String user,String journey,String request,Map<String,Object> query,EffectiveColorPolicy colors,
            GarmentTaskContract task,Set<String> overrides,com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Constraints requirements){
        var owners=jdbc.query("SELECT scoped_user_id FROM storefront_journeys WHERE id=? FOR UPDATE",(rs,n)->rs.getString(1),journey);
        if(owners.size()!=1||!owners.getFirst().equals(user))throw new IllegalArgumentException("FOREIGN_TASK_SNAPSHOT");
        var lease=GarmentTaskContext.lease();
        if(lease!=null){var valid=jdbc.queryForObject("SELECT COUNT(*) FROM storefront_web_request WHERE journey_id=? AND request_id=? AND status='RUNNING' AND lease_owner=? AND attempt_count=? AND lease_until>CURRENT_TIMESTAMP(6)",Integer.class,journey,request,lease.worker(),lease.epoch());
            if(valid==null||valid!=1)throw new IllegalArgumentException("TASK_EXECUTION_LEASE_CHANGED");}
        var old=load(user,journey,request).orElse(null);
        var next=new FashionTaskSnapshot(user,journey,request,old==null?1:old.revision()+1,query,colors.constraints(),task,overrides,FashionColorTaxonomy.version(),requirements);
        if(old!=null&&old.fingerprint().equals(next.fingerprint()))next=old;
        else jdbc.update("INSERT INTO storefront_task_snapshots(scoped_user_id,journey_id,request_id,revision,fingerprint,snapshot_json) VALUES(?,?,?,?,?,CAST(? AS JSON))",user,journey,request,next.revision(),next.fingerprint(),encode(next));
        checkpoint(next,"CONFIRMED",Map.of("fingerprint",next.fingerprint()));
        bind(next);
        PipelineDiagnostics.record("TASK_STATE_COMMITTED",Map.of("sourceRequest",request,"revision",next.revision(),"fingerprint",next.fingerprint(),"query",next.query(),"colorPolicyHash",next.policy().hash()));
        return next;
    }
    @Transactional
    public FashionTaskSnapshot commitCurrent(Map<String,Object> query,Set<String> overrides){
        var o=RecommendationPreferenceContext.current();if(o==null||o.journeyId().isBlank())return null;
        return commit(o.userId(),o.journeyId(),o.requestId(),query,EffectiveColorContext.current(),GarmentTaskContext.current(),overrides);
    }
    @Transactional
    public FashionTaskSnapshot commitCurrent(Map<String,Object> query,Set<String> overrides,com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Constraints requirements){
        var o=RecommendationPreferenceContext.current();if(o==null||o.journeyId().isBlank())return null;
        return commit(o.userId(),o.journeyId(),o.requestId(),query,EffectiveColorContext.current(),GarmentTaskContext.current(),overrides,requirements);
    }
    public Optional<FashionTaskSnapshot> load(String user,String journey,String request){
        return jdbc.query("SELECT snapshot_json FROM storefront_task_snapshots WHERE scoped_user_id=? AND journey_id=? AND request_id=? ORDER BY revision DESC LIMIT 1",(rs,n)->decode(rs.getString(1)),user,journey,request).stream().findFirst();
    }
    public void bind(FashionTaskSnapshot snapshot){
        if(!FashionTaskExecution.active())return;
        var q=json.convertValue(snapshot.query(),StorefrontVisualGuideService.Query.class);
        var state=new VisualRecommendationContext.State(snapshot.overrides(),g->StorefrontVisualGuideService.exact(q,g),q.occasion(),
            new VisualRecommendationContext.Facts(snapshot.query(),null,q.offSeason()),g->StorefrontVisualGuideService.exact(q.withoutPositiveColor(),g));
        Runnable verify=()->verify(snapshot);
        FashionTaskExecution.bind(snapshot,state,verify);
        EffectiveColorContext.adoptVerified(snapshot.policy(),verify);
        VisualRecommendationContext.replaceSearchSheet(snapshot.overrides(),q.occasion(),state.facts(),state.gate(),state.approximateGate());
    }
    public void verify(FashionTaskSnapshot snapshot){
        var current=load(snapshot.user(),snapshot.journey(),snapshot.request()).orElseThrow(()->new IllegalStateException("Task snapshot missing"));
        if(current.revision()!=snapshot.revision()||!current.fingerprint().equals(snapshot.fingerprint()))throw new IllegalStateException("Task execution revision changed");
        if(!snapshot.paletteVersion().equals(FashionColorTaxonomy.version()))throw new IllegalStateException("颜色词库已更新，请重试");
    }
    public void checkpoint(FashionTaskSnapshot s,String stage,Object details){
        if(!Set.of("CONFIRMED","RETRIEVED","DELIVERED","DELIVERY_REJECTED").contains(stage))throw new IllegalArgumentException("Invalid task checkpoint");
        jdbc.update("INSERT INTO storefront_task_checkpoints(scoped_user_id,journey_id,request_id,revision,stage,details_json) VALUES(?,?,?,?,?,CAST(? AS JSON)) ON DUPLICATE KEY UPDATE details_json=VALUES(details_json)",s.user(),s.journey(),s.request(),s.revision(),stage,encode(details));
        PipelineDiagnostics.record("TASK_CHECKPOINT",Map.of("sourceRequest",s.request(),"revision",s.revision(),"stage",stage));
    }
    public void stage(String user,String journey,String request,com.example.ykdsummer.localchat.LocalChatController.MessageView reply){
        var s=load(user,journey,request).orElse(null);if(s==null||reply.attachments().isEmpty()
            ||reply.attachments().stream().anyMatch(a->a.selectionAction()==null||!StorefrontCandidatePresentation.supported(a.selectionAction().type())))return;
        // Bounded private recovery data. No bytes are published before delivery checks pass.
        if(encode(reply).length()>12_000_000)return;
        checkpoint(s,"RETRIEVED",Map.of("readOnly",true,"fingerprint",s.fingerprint(),"reply",reply));
    }
    public boolean hasStaged(String user,String journey,String request){return staged(user,journey,request).isPresent();}
    private Optional<com.fasterxml.jackson.databind.JsonNode> staged(String user,String journey,String request){
        return jdbc.query("SELECT c.details_json FROM storefront_task_checkpoints c JOIN storefront_task_snapshots s ON s.scoped_user_id=c.scoped_user_id AND s.journey_id=c.journey_id AND s.request_id=c.request_id AND s.revision=c.revision WHERE c.scoped_user_id=? AND c.journey_id=? AND c.request_id=? AND c.stage='RETRIEVED' AND c.updated_at>TIMESTAMPADD(MINUTE,-30,CURRENT_TIMESTAMP(6)) ORDER BY c.revision DESC LIMIT 1",(rs,n)->{
            try{return json.readTree(rs.getString(1));}catch(Exception e){throw new IllegalStateException("Invalid delivery checkpoint",e);}},user,journey,request).stream().findFirst();
    }
    @Transactional
    public com.example.ykdsummer.localchat.LocalChatController.MessageView resume(String user,String journey,String request,String source){
        var data=staged(user,journey,source).orElse(null);if(data==null||!data.path("readOnly").asBoolean())return null;
        var s=load(user,journey,source).orElse(null);if(s==null||!s.fingerprint().equals(data.path("fingerprint").asText()))return null;
        // Palette changes require fresh retrieval; replaying stored bytes cannot repair their evidence.
        if(!s.paletteVersion().equals(FashionColorTaxonomy.version()))return null;
        var policy=colorPolicies==null?s.policy():colorPolicies.apply(user,journey,request,s.colors(),true,"ALL");
        GarmentTaskContract t=s.garmentTask();
        if(t!=null){var c=t.conditions();var conditions=new com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Constraints(c.category(),c.hard(),c.soft(),policy.constraints(),c.garments(),c.preserved());
            t=new GarmentTaskContract(t.taskId(),t.revision()+1,user,journey,request,t.preserved(),conditions,t.query(),t.shownCandidates());GarmentTaskContext.bind(t);}
        commit(user,journey,request,s.query(),policy,t,s.overrides(),s.requirements());
        // Buttons continue the resumed version. They must not reopen the unrelated newer guide sheet.
        jdbc.update("UPDATE fashion_visual_guide_state SET request_version=?,state_json=JSON_SET(state_json,'$.version',?,'$.query',CAST(? AS JSON),'$.proposals',JSON_ARRAY(),'$.conflicts',JSON_ARRAY(),'$.resultCodes',JSON_ARRAY()) WHERE journey_id=? AND scoped_user_id=?",request,request,encode(s.query()),journey,user);
        var reply=json.convertValue(data.path("reply"),com.example.ykdsummer.localchat.LocalChatController.MessageView.class);
        final var restored=t;
        var actions=reply.actions().stream().filter(a->restored!=null&&a.id().startsWith("GARMENT_")).map(a->new com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction(
            a.id().split("\\|")[0]+"|"+request+"|"+restored.revision(),a.label())).toList();
        PipelineDiagnostics.record("TASK_DELIVERY_RESUMED",Map.of("sourceRequest",source,"request",request,"modelCalls",0,"retrievalCalls",0));
        return new com.example.ykdsummer.localchat.LocalChatController.MessageView(reply.kind(),reply.text(),reply.attachments(),actions);
    }
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay=3_600_000)
    public void discardExpiredRecoveryBytes(){jdbc.update("DELETE FROM storefront_task_checkpoints WHERE stage='RETRIEVED' AND updated_at<TIMESTAMPADD(MINUTE,-30,CURRENT_TIMESTAMP(6))");}
    private FashionTaskSnapshot decode(String raw){try{return json.readValue(raw,FashionTaskSnapshot.class);}catch(Exception e){throw new IllegalStateException("Invalid task snapshot",e);}}
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException(e);}}
}
