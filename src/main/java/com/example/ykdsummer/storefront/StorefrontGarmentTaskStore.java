package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Stores internal task snapshots separately from the immutable, hashed ingress payload. */
@Service
@ConditionalOnProperty(prefix="app.storefront",name="enabled",havingValue="true")
public class StorefrontGarmentTaskStore {
    private final JdbcTemplate jdbc;private final ObjectMapper json;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private StorefrontTaskStateStore taskStates;
    private final ObjectProvider<StorefrontQuotedOutfitService> quoted;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private ColorPolicyStore colorPolicies;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private FashionExternalOutfitPageStore pages;
    public StorefrontGarmentTaskStore(JdbcTemplate jdbc,ObjectMapper json,ObjectProvider<StorefrontQuotedOutfitService> quoted){this.jdbc=jdbc;this.json=json;this.quoted=quoted;}
    public String problem(LlmToolRoutePlanner.Plan plan){
        if(plan==null||plan.decision()!=LlmToolRoutePlanner.Decision.ROUTE)return "";
        var kept=plan.constraints().preserved();
        if(plan.selectedTools().contains("search_quoted_companions")&&!plan.source().equals("EXTERNAL_CANDIDATE"))return "衣物任务：search_quoted_companions仅检索外部目录，个人衣橱须使用search_wardrobe等对应来源工具，不能擅自改来源";
        if(kept.isEmpty()){
            if(QuotedImageContext.scoped()&&plan.selectedTools().contains("find_external_outfits")&&Set.of("TOP","BOTTOM","OUTERWEAR","PANTS").contains(plan.targetSlot())&&plan.constraints().garments().size()>1)
                return "衣物任务：单部位目标与整套重选矛盾；保留原件须填写preserved，只将另一部位放garments，真正新找整套才声明OUTFIT目标";
            if(plan.selectedTools().contains("search_quoted_companions")||QuotedImageContext.scoped()&&"COMPANION_SEARCH".equals(plan.intent()))
                return "衣物任务：保留引用中的原衣物必须填写constraints.preserved准确句柄，仅将另一部位放入garments，并使用search_quoted_companions";
            return "";
        }
        try{
            var roles=kept.stream().map(FashionPreservedGarment::role).toList();
            if(plan.constraints().garments().size()==1&&!plan.constraints().category().isBlank()&&!FashionAttributeCatalog.sameCategoryFamily(plan.constraints().category(),plan.constraints().garments().getFirst().category()))throw new IllegalArgumentException("category必须属于新找部位，不是保留原件的品类");
            if(plan.constraints().garments().stream().anyMatch(g->roles.contains(g.role())))throw new IllegalArgumentException("PRESERVED_ROLE_RETRIEVED：原件不能同时作为新检索目标");
            boolean quoteLinked=!QuotedImageContext.scoped();
            for(var p:kept){
                var g=quoted.getObject().resolveTaskGarment(p.origin(),p.id(),false);if(!g.role().equals(p.role()))throw new IllegalArgumentException("保留衣物角色与真实来源不一致");
                if(QuotedImageContext.scoped()){
                    var q=QuotedImageContext.current();
                    quoteLinked|=p.origin().equals("QUOTED")||q.kind().equals("OWN_PHOTO")&&g.origin()!=null&&g.origin().sourceAssetId().equals(q.assetId())&&g.origin().sourceVersion()==q.version()
                        ||q.kind().equals("CATALOG_ITEM")&&!q.candidateCode().isBlank()&&q.candidateCode().equals(g.candidateCode())
                        ||q.garments().stream().anyMatch(old->GarmentTaskContract.identity(old).equals(GarmentTaskContract.identity(g)));
                }
            }
            if(!quoteLinked)throw new IllegalArgumentException("保留对象必须来自本轮明确引用，不能换成另一个本人衣物或当前选款");
            if(!plan.constraints().garments().isEmpty()&&plan.selectedTools().contains("find_external_outfits"))throw new IllegalArgumentException("固定原件的互补检索不能改走整套重选");
            if(QuotedImageContext.scoped()&&plan.source().equals("EXTERNAL_CANDIDATE")&&!plan.constraints().garments().isEmpty()&&!plan.selectedTools().contains("search_quoted_companions"))throw new IllegalArgumentException("引用原件的新衣物检索应使用search_quoted_companions");
            return "";
        }catch(IllegalArgumentException invalid){return "衣物任务："+invalid.getMessage();}
    }
    @org.springframework.transaction.annotation.Transactional
    public GarmentTaskContract bind(LlmToolRoutePlanner.Plan plan){
        var o=RecommendationPreferenceContext.current();if(o==null||o.journeyId().isBlank())return null;
        var kept=plan.constraints().preserved();
        // Existing ordinary companion plans already carry exact, owner-checked catalog references.
        if(kept.isEmpty()&&plan.selectedTools().contains("recommend_external_companion_garments"))
            kept=plan.references().stream().filter(r->r.type().equals("EXTERNAL_CANDIDATE")&&RetainedGarmentContext.matches(o.userId(),r))
                .map(r->new FashionPreservedGarment(role(RetainedGarmentContext.current().garments().stream().filter(g->g.candidateCode().equals(r.id())).findFirst().orElseThrow().categoryCode()),"CATALOG",r.id(),"")).toList();
        if(kept.isEmpty()&&plan.selectedTools().contains("search_temporary_garment_candidates")){
            var handles=new ArrayList<FashionPreservedGarment>();
            for(var r:plan.references())if(r.type().equals("TEMPORARY_GARMENT")){
                var original=quoted.getObject().resolveTaskGarment("OWN_PHOTO",r.id(),false);
                if(plan.constraints().garments().stream().noneMatch(g->g.role().equals(original.role())))handles.add(new FashionPreservedGarment(original.role(),"OWN_PHOTO",r.id(),""));
            }
            kept=handles;
        }
        if(kept.isEmpty()){
            if(plan.selectedTools().stream().anyMatch(Set.of("search_fashion_products","find_external_outfits","search_wardrobe","search_temporary_garment_candidates")::contains))clearActive();
            return null;
        }
        var garments=kept.stream().map(p->quoted.getObject().resolveTaskGarment(p.origin(),p.id(),false)).toList();
        var c=plan.constraints();
        var complete=new LlmToolRoutePlanner.Constraints(c.category(),c.hard(),c.soft(),EffectiveColorContext.current().constraints(),c.garments(),kept);
        return bindResolved(garments,complete);
    }
    private GarmentTaskContract bindResolved(List<FashionSelectedOutfitStore.Garment> garments,LlmToolRoutePlanner.Constraints complete){
        var o=RecommendationPreferenceContext.current();
        var rows=jdbc.query("SELECT JSON_EXTRACT(state_json,'$.query') FROM fashion_visual_guide_state WHERE journey_id=? AND scoped_user_id=?",(rs,n)->rs.getString(1),o.journeyId(),o.userId());
        Map<String,Object> query=Map.of();try{if(!rows.isEmpty()&&rows.getFirst()!=null&&!rows.getFirst().equals("null"))query=json.readValue(rows.getFirst(),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});}catch(Exception invalid){throw new IllegalStateException("Stored query is invalid",invalid);}
        return bindResolved(garments,complete,query);
    }
    private GarmentTaskContract bindResolved(List<FashionSelectedOutfitStore.Garment> garments,LlmToolRoutePlanner.Constraints complete,Map<String,Object> query){
        var o=RecommendationPreferenceContext.current();var previous=active(o.userId(),o.journeyId()).orElse(null);
        String id=o.requestId();int revision=1;
        if(previous!=null&&previous.preserved().stream().map(GarmentTaskContract::identity).toList().equals(garments.stream().map(GarmentTaskContract::identity).toList())){id=previous.taskId();revision=previous.revision()+1;}
        var task=new GarmentTaskContract(id,revision,o.userId(),o.journeyId(),o.requestId(),garments,complete,query,previous!=null&&id.equals(previous.taskId())?previous.shownCandidates():Set.of());
        save(task);GarmentTaskContext.bind(task);return task;
    }
    @org.springframework.transaction.annotation.Transactional
    public void bindGuide(FashionExternalCandidate anchor,StorefrontVisualGuideService.Query query){
        var predicates=new ArrayList<>(query.predicates());
        var values=new LinkedHashMap<String,String>(query.shape());values.put("FIT",query.fit());values.put("STYLE",query.style());values.put("PATTERN",query.pattern());
        values.forEach((key,value)->{if(!value.isBlank())predicates.add(new FashionQueryPredicate(FashionQueryPredicate.Attribute.valueOf(key),FashionQueryPredicate.Polarity.INCLUDE,value,FashionQueryPredicate.Strength.HARD,"已确认条件"));});
        query.excluded().forEach((key,items)->{if(!Set.of("COLOR","COLOR_TONE","FABRIC_APPEARANCE").contains(key))for(var value:items)predicates.add(new FashionQueryPredicate(FashionQueryPredicate.Attribute.valueOf(key),FashionQueryPredicate.Polarity.EXCLUDE,value,FashionQueryPredicate.Strength.HARD,"已确认条件"));});
        var target=new FashionGarmentRequirement(role(query.category()),query.category(),"已确认条件",predicates.stream().distinct().toList());
        var handle=new FashionPreservedGarment(role(anchor.categoryCode()),"CATALOG",anchor.candidateCode(),"");
        var fixed=new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,anchor.candidateCode(),anchor.displayName(),handle.role(),anchor.subCategoryCode(),anchor.colorPrimary(),FashionReferenceImportService.PUBLIC_ASSET_OWNER,anchor.imageAssetId(),anchor.imageAssetVersion());
        bindResolved(List.of(fixed),new LlmToolRoutePlanner.Constraints(query.category(),Set.of(),Set.of(),EffectiveColorContext.current().constraints(),List.of(target),List.of(handle)),json.convertValue(query,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}));
    }
    public GarmentTaskContract resume(String request,int revision){
        var o=RecommendationPreferenceContext.current();var task=byRequest(o.userId(),o.journeyId(),request).orElseThrow(()->new IllegalArgumentException("原选款任务不可用"));
        if(task.revision()!=revision)throw new IllegalArgumentException("选款版本不一致，请使用原消息的最新按钮");
        GarmentTaskContext.offer(task);
        var fresh=task.conditions().preserved().stream().map(p->quoted.getObject().resolveTaskGarment(p.origin(),p.id(),false)).toList();
        var shown=new LinkedHashSet<>(task.shownCandidates());active(o.userId(),o.journeyId()).filter(t->t.taskId().equals(task.taskId())).ifPresent(t->shown.addAll(t.shownCandidates()));
        var next=new GarmentTaskContract(task.taskId(),task.revision()+1,task.user(),task.journey(),o.requestId(),fresh,task.conditions(),task.query(),shown);
        save(next);GarmentTaskContext.bind(next);return next;
    }
    public void save(GarmentTaskContract task){
        var o=RecommendationPreferenceContext.current();
        if(o==null||!o.userId().equals(task.user())||!o.journeyId().equals(task.journey()))throw new IllegalArgumentException("FOREIGN_TASK");
        String value=encode(task);
        var lease=GarmentTaskContext.lease();if(lease==null||lease.epoch()<1)throw new IllegalStateException("缺少衣物任务租约");
        int changed=jdbc.update("UPDATE storefront_web_request r JOIN storefront_journeys j ON j.id=r.journey_id SET r.progress_json=JSON_SET(COALESCE(r.progress_json,JSON_OBJECT()),'$.internalGarmentTask',CAST(? AS JSON)) WHERE r.journey_id=? AND r.request_id=? AND j.scoped_user_id=? AND r.status='RUNNING' AND r.lease_owner=? AND r.attempt_count=? AND r.lease_until>CURRENT_TIMESTAMP(6) AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6)",value,task.journey(),o.requestId(),task.user(),lease.worker(),lease.epoch());
        if(changed!=1)throw new IllegalStateException("任务租约已变化，未保存或发布新的衣物结果");
        var initial=json.valueToTree(new StorefrontVisualGuideService.State(o.requestId(),new StorefrontVisualGuideService.Query("","","","","","","",false,false,""),null,false,List.of(),List.of(),Set.of(),List.of(),""));
        ((com.fasterxml.jackson.databind.node.ObjectNode)initial).set("garmentTask",json.valueToTree(task));
        jdbc.update("INSERT INTO fashion_visual_guide_state(journey_id,scoped_user_id,request_version,state_json) VALUES(?,?,?,CAST(? AS JSON)) ON DUPLICATE KEY UPDATE state_json=JSON_SET(state_json,'$.garmentTask',CAST(? AS JSON))",task.journey(),task.user(),o.requestId(),encode(initial),value);
        PipelineDiagnostics.record("TASK_BOUND",Map.of("taskId",task.taskId(),"revision",task.revision(),"preserved",task.preserved(),"requested",task.conditions().garments()));
        if(taskStates!=null&&!task.query().isEmpty())taskStates.commit(task.user(),task.journey(),o.requestId(),task.query(),new EffectiveColorPolicy(task.conditions().colors()),task,Set.of());
    }
    public Optional<GarmentTaskContract> active(String user,String journey){
        var rows=jdbc.query("SELECT JSON_EXTRACT(state_json,'$.garmentTask') FROM fashion_visual_guide_state WHERE journey_id=? AND scoped_user_id=?",(rs,n)->rs.getString(1),journey,user);
        return rows.isEmpty()?Optional.empty():decode(rows.getFirst(),user,journey);
    }
    public void clearActive(){
        var o=RecommendationPreferenceContext.current();var lease=GarmentTaskContext.lease();if(o==null||lease==null||lease.epoch()<1)return;
        jdbc.update("UPDATE fashion_visual_guide_state s JOIN storefront_web_request r ON r.journey_id=s.journey_id AND r.request_id=? SET s.state_json=JSON_REMOVE(s.state_json,'$.garmentTask') WHERE s.journey_id=? AND s.scoped_user_id=? AND r.status='RUNNING' AND r.lease_owner=? AND r.attempt_count=? AND r.lease_until>CURRENT_TIMESTAMP(6)",o.requestId(),o.journeyId(),o.userId(),lease.worker(),lease.epoch());
        GarmentTaskContext.clear();
    }
    public Optional<FashionSearchPlanVerifier.Verification> simpleVerification(LlmToolRoutePlanner.Plan plan){
        if(plan.constraints().preserved().isEmpty()||plan.constraints().garments().size()!=1||!plan.experts().isEmpty()
                ||!plan.constraints().hard().isEmpty()||!plan.constraints().soft().isEmpty()||!problem(plan).isBlank())return Optional.empty();
        var prior=GarmentTaskContext.available();
        boolean same=prior!=null&&prior.conditions().preserved().equals(plan.constraints().preserved())
                &&prior.conditions().garments().stream().map(FashionGarmentRequirement::category).toList().equals(plan.constraints().garments().stream().map(FashionGarmentRequirement::category).toList());
        PipelineDiagnostics.record("SEARCH_VERIFICATION_REUSED",Map.of("reason","EXACT_SOURCE_SINGLE_TARGET_CODE_CHECK","task",prior==null?"":prior.taskId()));
        return Optional.of(enforceTarget(plan,new FashionSearchPlanVerifier.Verification(same?"REFINE":"NEW_TARGET",Set.of("garments","colors"),Set.of())));
    }
    /** Changing the searched body slot is a structural fact, even if a semantic reviewer says REFINE. */
    public FashionSearchPlanVerifier.Verification enforceTarget(LlmToolRoutePlanner.Plan plan,FashionSearchPlanVerifier.Verification checked){
        var o=RecommendationPreferenceContext.current();if(o==null)return checked;
        String target=StorefrontSearchStateCompiler.targetOf(plan);
        var rows=jdbc.query("SELECT JSON_UNQUOTE(JSON_EXTRACT(state_json,'$.query.category')) FROM fashion_visual_guide_state WHERE journey_id=? AND scoped_user_id=?",(rs,n)->rs.getString(1),o.journeyId(),o.userId());
        boolean changed=!rows.isEmpty()&&StorefrontSearchStateCompiler.changesTarget(rows.getFirst(),target);
        var previous=GarmentTaskContext.available();if(previous==null)previous=active(o.userId(),o.journeyId()).orElse(null);
        if(previous!=null&&!plan.constraints().preserved().isEmpty())changed|=!previous.preserved().stream().map(FashionSelectedOutfitStore.Garment::role).toList().equals(plan.constraints().preserved().stream().map(FashionPreservedGarment::role).toList());
        if(!changed)return checked;
        PipelineDiagnostics.record("TASK_TARGET_SWITCH",Map.of("oldTarget",rows.isEmpty()?"":Objects.toString(rows.getFirst(),""),"newTarget",target,"clearedLifetime","TARGET"));
        return new FashionSearchPlanVerifier.Verification("NEW_TARGET",checked.changedFields(),checked.clearedFields());
    }
    public Optional<GarmentTaskContract> byRequest(String user,String journey,String request){
        var rows=jdbc.query("SELECT JSON_EXTRACT(r.progress_json,'$.internalGarmentTask') FROM storefront_web_request r JOIN storefront_journeys j ON j.id=r.journey_id WHERE r.journey_id=? AND r.request_id=? AND j.scoped_user_id=?",(rs,n)->rs.getString(1),journey,request,user);
        return rows.isEmpty()?Optional.empty():decode(rows.getFirst(),user,journey);
    }
    @org.springframework.transaction.annotation.Transactional
    public void bindRecommendation(String recommendation,FashionSelectedOutfitStore.Option option){
        if(recommendation==null||!recommendation.startsWith("gt:"))return;
        var o=RecommendationPreferenceContext.current();if(o==null)throw new IllegalArgumentException("缺少选款任务作用域");
        var sources=option.evidence().stream().filter(e->e.startsWith("task-request=")).map(e->e.substring("task-request=".length())).distinct().toList();
        if(sources.size()!=1)throw new IllegalArgumentException("候选页缺少唯一的后台任务来源");String request=sources.getFirst();
        var task=byRequest(o.userId(),o.journeyId(),request).orElseThrow(()->new IllegalArgumentException("原选款任务已不可用，请重新引用衣物"));
        GarmentTaskContext.offer(task);
        var fixed=task.conditions().preserved().stream().map(p->quoted.getObject().resolveTaskGarment(p.origin(),p.id(),false)).toList();
        if(!fixed.stream().map(GarmentTaskContract::identity).toList().equals(task.preserved().stream().map(GarmentTaskContract::identity).toList()))throw new IllegalArgumentException("原件来源已变化");
        EffectiveColorContext.verifyCurrent();
        var policy=colorPolicies==null?new EffectiveColorPolicy(task.conditions().colors()):colorPolicies.apply(o.userId(),o.journeyId(),o.requestId(),task.conditions().colors(),true,"ALL");
        EffectiveColorContext.adoptVerified(policy,()->{if(colorPolicies!=null)colorPolicies.verifyCurrent(o.userId(),o.journeyId(),policy);});
        var c=task.conditions();var conditions=new LlmToolRoutePlanner.Constraints(c.category(),c.hard(),c.soft(),policy.constraints(),c.garments(),c.preserved());
        var selected=new GarmentTaskContract(task.taskId(),task.revision()+1,task.user(),task.journey(),o.requestId(),fixed,conditions,task.query(),task.shownCandidates());
        save(selected);GarmentTaskContext.bind(selected);
        if(!task.query().isEmpty()){
            var query=json.convertValue(task.query(),StorefrontVisualGuideService.Query.class);
            VisualRecommendationContext.replaceSearchSheet(query.occasion(),new VisualRecommendationContext.Facts(task.query(),null,query.offSeason()),g->StorefrontVisualGuideService.exact(query,g),g->StorefrontVisualGuideService.exact(query.withoutPositiveColor(),g));
            jdbc.update("UPDATE fashion_visual_guide_state SET state_json=JSON_SET(state_json,'$.query',CAST(? AS JSON)) WHERE journey_id=? AND scoped_user_id=?",encode(query),task.journey(),task.user());
        }
    }
    public static String recommendationId(){
        var o=RecommendationPreferenceContext.current();var task=GarmentTaskContext.current();
        return task==null||o==null?UUID.randomUUID().toString():"gt:"+UUID.randomUUID().toString().replace("-","");
    }
    @org.springframework.transaction.annotation.Transactional
    public void publish(GarmentTaskContract task,String recommendation,List<FashionSelectedOutfitStore.Option> options){
        if(pages==null)throw new IllegalStateException("候选页保存不可用");
        options.forEach(task::verify);pages.save(task.user(),recommendation,options);save(task);
    }
    private Optional<GarmentTaskContract> decode(String raw,String user,String journey){
        if(raw==null||raw.equals("null"))return Optional.empty();
        try{var t=json.readValue(raw,GarmentTaskContract.class);return user.equals(t.user())&&journey.equals(t.journey())?Optional.of(t):Optional.empty();}catch(Exception invalid){throw new IllegalStateException("Stored garment task is invalid",invalid);}
    }
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception invalid){throw new IllegalStateException(invalid);}}
    private static String role(String category){return FashionAttributeCatalog.sameCategoryFamily(category,"BOTTOM")?"BOTTOM":FashionAttributeCatalog.sameCategoryFamily(category,"OUTERWEAR")?"OUTERWEAR":"TOP";}
}
