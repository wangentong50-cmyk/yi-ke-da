package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.localchat.LocalChatController.AttachmentView;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

/** Catalog facts and historical query facts are resolved separately; titles are never parsed as authority. */
@Service
@ConditionalOnProperty(prefix="app.storefront",name="enabled",havingValue="true")
public class StorefrontCandidatePresentation {
    private static final ObjectMapper JSON=new ObjectMapper();
    private final JdbcTemplate jdbc;
    private final FashionDatasetCandidateService catalog;
    private final FashionExternalSelectionStore selections;
    private final TemporaryGarmentReferenceStore temporary;
    private final LocalImageAssetStore images;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private ColorPolicyStore colorPolicies;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private StorefrontTaskStateStore taskStates;
    public static final class DeliveryRejected extends IllegalStateException {
        private final String code;
        public DeliveryRejected(String code,String message){super(message);this.code=code;}
        public String code(){return code;}
    }
    private record DeliverySnapshot(String user,String journey,String request,Map<String,Object> query,EffectiveColorPolicy policy,Set<String> overrides,String authority) { }
    public StorefrontCandidatePresentation(JdbcTemplate jdbc,FashionDatasetCandidateService catalog,
            FashionExternalSelectionStore selections,TemporaryGarmentReferenceStore temporary,LocalImageAssetStore images) {
        this.jdbc=jdbc;this.catalog=catalog;this.selections=selections;this.temporary=temporary;this.images=images;
    }
    public AttachmentView capture(String journey,String version,AttachmentView attachment) {
        if(attachment.selectionAction()==null||!supported(attachment.selectionAction().type()))return attachment;
        return captureAll(journey,version,List.of(attachment)).getFirst();
    }
    /** Preserve retrieval provenance privately; final eligibility is still checked before publication. */
    public List<AttachmentView> recoveryMetadata(String journey,String request,List<AttachmentView> attachments){
        var snapshot=deliverySnapshot(journey,request);if(snapshot==null)return attachments;
        return attachments.stream().map(a->capture(snapshot,a,false)).toList();
    }
    /** One immutable condition snapshot for the entire batch; no stale outer query is merged. */
    public List<AttachmentView> captureAll(String journey,String version,List<AttachmentView> attachments){
        if(attachments.stream().noneMatch(a->a.selectionAction()!=null&&supported(a.selectionAction().type())))return List.copyOf(attachments);
        var snapshot=deliverySnapshot(journey,version);if(snapshot==null)return List.copyOf(attachments);
        if(!snapshot.authority().startsWith("TASK_REVISION:"))try{EffectiveColorContext.verifyCurrent();}catch(IllegalStateException changed){throw new DeliveryRejected("DELIVERY_CONTEXT_CHANGED","颜色条件或词库已更新，需要重新核对结果");}
        StorefrontVisualGuideService.Query q;
        try{q=snapshot.query().isEmpty()?null:JSON.convertValue(snapshot.query(),StorefrontVisualGuideService.Query.class);}
        catch(IllegalArgumentException invalid){throw new DeliveryRejected("DELIVERY_STATE_INVALID","本次已确认的找款条件暂不可用");}
        var facts=new VisualRecommendationContext.Facts(snapshot.query(),null,q!=null&&q.offSeason());
        var state=new VisualRecommendationContext.State(snapshot.overrides(),g->q==null||StorefrontVisualGuideService.exact(q,g),q==null?"":q.occasion(),facts,
            g->q==null||StorefrontVisualGuideService.exact(q.withoutPositiveColor(),g));
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("DELIVERY_SNAPSHOT_BOUND",Map.of("sourceRequest",version,"authority",snapshot.authority(),"query",snapshot.query(),"colorPolicyHash",snapshot.policy().hash()));
        try(var visual=VisualRecommendationContext.open(state);var colors=EffectiveColorContext.open(snapshot.policy(),()->{
            if(taskStates!=null&&snapshot.authority().startsWith("TASK_REVISION:")){
                var saved=taskStates.load(snapshot.user(),journey,version).orElseThrow(()->new DeliveryRejected("DELIVERY_TASK_CHANGED","本次任务快照已变化"));
                if(!snapshot.authority().equals("TASK_REVISION:"+saved.revision()))throw new DeliveryRejected("DELIVERY_TASK_CHANGED","本次任务版本已变化");
                try{taskStates.verify(saved);}catch(IllegalStateException changed){throw new DeliveryRejected("DELIVERY_TASK_CHANGED","本次任务版本或词库已变化，请按原要求重试");}
            }else if(colorPolicies!=null)try{colorPolicies.verifyCurrent(snapshot.user(),journey,snapshot.policy());}catch(IllegalStateException changed){throw new DeliveryRejected("DELIVERY_POLICY_CHANGED","找款条件已更新，需要按原要求重新核对结果");}
        })){
            var result=attachments.stream().map(a->capture(snapshot,a)).toList();
            com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("DELIVERY_SNAPSHOT_CHECK",Map.of("sourceRequest",version,"passed",true,"count",result.size(),"colorPolicyHash",snapshot.policy().hash()));
            return result;
        }catch(DeliveryRejected rejected){throw rejected;}
        catch(IllegalArgumentException conflict){throw new DeliveryRejected("DELIVERY_CONDITIONS_CONFLICT","当前找款条件需要重新核对");
        }
    }
    private DeliverySnapshot deliverySnapshot(String journey,String request){
        String user=jdbc.query("SELECT scoped_user_id FROM storefront_journeys WHERE id=?",rs->rs.next()?rs.getString(1):null,journey);if(user==null)return null;
        var owner=RecommendationPreferenceContext.current();if(owner!=null&&(!owner.userId().equals(user)||!owner.journeyId().equals(journey)))throw new DeliveryRejected("DELIVERY_SCOPE_CHANGED","本次选款会话已变化");
        if(taskStates!=null){
            var committed=taskStates.load(user,journey,request).orElse(null);
            if(committed!=null){
                try{taskStates.verify(committed);}catch(IllegalStateException changed){throw new DeliveryRejected("DELIVERY_TASK_CHANGED","本次任务版本已变化，请按原要求重试");}
                return new DeliverySnapshot(user,journey,request,committed.query(),committed.policy(),committed.overrides(),"TASK_REVISION:"+committed.revision());
            }
        }
        var rows=jdbc.query("SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=?",(rs,n)->{try{return JSON.readTree(rs.getString(1));}catch(Exception invalid){throw new DeliveryRejected("DELIVERY_STATE_INVALID","本次找款条件暂不可用");}},journey);
        var saved=rows.isEmpty()?JSON.createObjectNode():rows.getFirst();
        Map<String,Object> query=saved.path("query").isObject()?JSON.convertValue(saved.path("query"),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}):Map.of();
        var task=com.example.ykdsummer.ai.orchestration.GarmentTaskContext.current();boolean bound=task!=null;
        if(bound&&(!task.user().equals(user)||!task.journey().equals(journey)||!task.sourceRequest().equals(request)))throw new DeliveryRejected("DELIVERY_TASK_CHANGED","本次衣物任务版本已变化");
        if(bound&&!task.query().isEmpty())query=task.query();
        var policy=colorPolicies==null?EffectiveColorContext.current():colorPolicies.load(user,journey);
        if(bound){var expected=new EffectiveColorPolicy(task.conditions().colors());if(colorPolicies!=null&&!policy.hash().equals(expected.hash()))throw new DeliveryRejected("DELIVERY_POLICY_CHANGED","找款条件已更新，需要按原要求重新核对结果");policy=expected;}
        var overrides=new LinkedHashSet<String>();
        // Only exceptions belonging to this exact committed query may survive a scope change.
        var current=VisualRecommendationContext.snapshot();if(current!=null&&current.facts().query().equals(query))overrides.addAll(current.overridden());
        if(saved.path("query").isObject()&&JSON.valueToTree(query).equals(saved.path("query")))for(var conflict:saved.path("conflicts"))if(conflict.path("key").isTextual())overrides.add(conflict.path("key").asText());
        return new DeliverySnapshot(user,journey,request,Map.copyOf(query),policy,Set.copyOf(overrides),bound?"BOUND_GARMENT_TASK":"COMMITTED_SEARCH_SHEET");
    }
    private AttachmentView capture(DeliverySnapshot snapshot,AttachmentView attachment) {
        return capture(snapshot,attachment,true);
    }
    private AttachmentView capture(DeliverySnapshot snapshot,AttachmentView attachment,boolean check) {
        var action=attachment.selectionAction();if(action==null||!supported(action.type()))return attachment;
        var c=catalog.findByCandidateCode(action.candidateId()).orElse(null);if(c==null){if(check&&snapshot.authority().startsWith("TASK_REVISION:"))throw new DeliveryRejected("DELIVERY_CANDIDATE_REMOVED","商品已更新，请按原要求重试");return attachment;}
        var previousSnapshot=attachment.candidateSnapshot();
        String user=snapshot.user();
        FashionColorMatch match=previousSnapshot!=null&&previousSnapshot.matches(c)?previousSnapshot.colorMatch():FashionColorMatch.unspecified();
        if("TEMPORARY_EXTERNAL_CANDIDATE".equals(action.type())) {
            var batch=temporary.currentExternalBatch(user,images).orElse(null);
            if(batch!=null&&batch.sessionId().equals(action.selectionSessionId()))match=batch.candidates().stream()
                .filter(v->v.candidateCode().equals(action.candidateId())).map(TemporaryGarmentReferenceStore.ExternalCandidate::colorMatch).findFirst().orElse(match);
        } else {
            var rec=selections.currentRecommendation(user).orElse(null);
            if(rec!=null&&rec.recommendationId().equals(action.recommendationId()))match=rec.options().stream()
                .filter(v->v.candidateCode().equals(action.candidateId())).map(FashionExternalSelectionStore.RecommendationOption::colorMatch).findFirst().orElse(match);
        }
        c=c.withColorMatch(match);
        // The current server-side recommendation holds whether this was an exact hit, an
        // approved substitute, or a secondary-color supplement. Restore it before the final
        // catalog gate; a raw catalog lookup otherwise incorrectly treats all three as exact.
        if(check&&!catalog.colorEligible(c))throw new DeliveryRejected("DELIVERY_CANDIDATE_REJECTED","本批候选尚未通过当前找款条件核对");
        if(previousSnapshot!=null)return previousSnapshot.matches(c)?attachment:
            new AttachmentView(c.displayName()+"（商品资料已更新，请重新核对颜色）",attachment.mediaType(),attachment.dataUrl(),attachment.selectionRank(),action);
        return new AttachmentView(c.displayLabel(),attachment.mediaType(),attachment.dataUrl(),attachment.selectionRank(),action,FashionCandidateSnapshot.of(c,snapshot.request()));
    }
    public static boolean supported(String type){return Set.of("CATALOG_CANDIDATE","EXTERNAL_COMPANION","TEMPORARY_EXTERNAL_CANDIDATE").contains(type);}
    public static FashionCandidateSnapshot snapshot(JsonNode attachment) {
        try{return attachment.path("candidateSnapshot").isObject()?JSON.treeToValue(attachment.path("candidateSnapshot"),FashionCandidateSnapshot.class):null;}
        catch(Exception invalid){return null;}
    }
    public static FashionExternalCandidate restore(FashionExternalCandidate c,FashionCandidateSnapshot snapshot) {
        if(snapshot==null)return c;
        return snapshot.matches(c)?c.withColorMatch(snapshot.colorMatch()):null;
    }
    public static FashionExternalCandidate restore(List<JsonNode> timeline,SelectionAction action,FashionExternalCandidate c) {
        for(int n=timeline.size()-1;n>=0;n--)for(var a:timeline.get(n).path("attachments")) {
            var s=a.path("selectionAction");
            if(action.candidateId().equals(s.path("candidateId").asText())&&action.type().equals(s.path("type").asText())
                &&Objects.equals(action.recommendationId(),s.path("recommendationId").asText(""))
                &&Objects.equals(action.selectionSessionId(),s.path("selectionSessionId").asText("")))return restore(c,snapshot(a));
        }
        return c;
    }
}
