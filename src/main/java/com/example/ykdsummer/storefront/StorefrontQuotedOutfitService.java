package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.FashionAttributeCatalog;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Uses explicit, request-bound sources; never selects a rank from an unrelated current page. */
@Service
@ConditionalOnProperty(prefix="app.storefront",name="enabled",havingValue="true")
public class StorefrontQuotedOutfitService {
    public static final class OriginalGarmentPreparationUnavailable extends IllegalStateException {
        public OriginalGarmentPreparationUnavailable(String message){super(message);}
    }
    public enum Origin { QUOTED, OWN_PHOTO, CATALOG, WARDROBE }
    public record Item(Origin origin,String id) { }
    private final JdbcTemplate jdbc;private final ObjectMapper json;private final LocalImageAssetStore images;
    private final TemporaryGarmentReferenceStore references;private final FashionDatasetCandidateService catalog;
    private final FashionSelectedOutfitStore outfits;private final FashionSelectedOutfitService boards;private final ToolArtifactCollector artifacts;
    @Autowired(required=false) private TemporaryGarmentCutoutPreparationService preparation;
    @Autowired(required=false) private TemporaryImageBufferCleanupService cleanup;
    @Autowired(required=false) private FashionVisualPreviewService wardrobe;
    @Autowired(required=false) private FashionExternalSelectionStore external;
    @Autowired(required=false) private FashionSelectedOutfitTryOnService tryOn;
    @Autowired(required=false) private LlmToolRoutePlanner planner;
    @Autowired(required=false) private StorefrontGarmentHistoryService history;
    @Autowired(required=false) private StorefrontGarmentTaskStore tasks;
    @Autowired(required=false) private FashionExternalCompanionRecommendationService companions;
    @Autowired(required=false) private FashionOutfitRetrievalService retrieval;
    @Autowired(required=false) private FashionRecommendationPreferences preferences;
    @Autowired(required=false) private FashionExternalOutfitPageStore pages;
    @Autowired(required=false) private ColorPolicyStore colorPolicies;
    @Autowired(required=false) private StorefrontSearchSheetStore searchSheets;
    public StorefrontQuotedOutfitService(JdbcTemplate jdbc,ObjectMapper json,LocalImageAssetStore images,TemporaryGarmentReferenceStore references,
            FashionDatasetCandidateService catalog,FashionSelectedOutfitStore outfits,FashionSelectedOutfitService boards,ToolArtifactCollector artifacts){
        this.jdbc=jdbc;this.json=json;this.images=images;this.references=references;this.catalog=catalog;this.outfits=outfits;this.boards=boards;this.artifacts=artifacts;
    }
    public String describe(){
        var q=quote();var items=new ArrayList<Map<String,Object>>();
        for(int i=0;i<q.garments().size();i++){var g=q.garments().get(i);items.add(Map.of("origin","QUOTED","id","quoted:"+i,"role",g.role(),"name",g.displayName(),"color",g.colorPrimary(),"imageNumbers",QuotedImageContext.sourceNumbers(g)));}
        for(var g:ownReferences(q))items.add(Map.of("origin","OWN_PHOTO","id",g.id(),"role",role(g.category()),"name",ownDisplayName(g),"color",g.color()));
        PipelineDiagnostics.record("QUOTED_GARMENTS_RESOLVED",Map.of("source",q.sourceRequestId(),"quotedCount",q.garments().size(),"ownCount",items.size()-q.garments().size()));
        return encode(Map.of("items",items,"hasOutfitProvenance",!q.garments().isEmpty(),"rule","QUOTED编号只对应此引用原搭配；已指定两件时直接compose_quoted_outfit，不重新检索或用当前候选序号。"));
    }
    public String compose(List<Item> requested){
        var q=quote();var items=requested==null?List.<Item>of():List.copyOf(requested);
        if(items.size()<2||items.size()>3)throw new IllegalArgumentException("请明确选择上衣和下装，最多再加一件外套");
        var selected=new ArrayList<FashionSelectedOutfitStore.Garment>();var slots=new HashSet<String>();boolean linked=false;
        // Validate all identifiers/slots before any optional cutout preparation can start.
        for(var item:items){
            var g=resolve(q,item,false);if(!slots.add(g.role()))throw new IllegalArgumentException("同一部位只能选择一件，不能同时保留两件上衣或裤子");
            selected.add(g);linked|=item.origin()==Origin.QUOTED||item.origin()==Origin.OWN_PHOTO&&g.origin()!=null&&QuotedImageContext.ownSource(g.origin().sourceAssetId(),g.origin().sourceVersion());
        }
        if(!linked||!slots.contains("BOTTOM")||Collections.disjoint(slots,Set.of("TOP","OUTERWEAR")))throw new IllegalArgumentException("搭配必须包含引用中的衣物，以及不同部位的上衣或下装");
        selected.clear();for(var item:items)selected.add(resolve(q,item,true));
        String summary=String.join(" + ",selected.stream().map(FashionSelectedOutfitStore.Garment::displayName).toList());
        var option=new FashionSelectedOutfitStore.Option(1,selected,summary,"QUOTED_OUTFIT",List.of("quote-source="+q.sourceRequestId(),"quote-image="+q.assetId()+":v"+q.version()));
        var board=boards.compose(q.user(),option); // Checks the same source, version, color and image contracts as normal outfits.
        // Commit only after a real board is deliverable. Failure leaves the previous selection and pages intact.
        references.clearActiveSelection(q.user());if(external!=null)external.clear(q.user());
        outfits.open(q.user(),"quoted:"+RecommendationPreferenceContext.current().requestId(),"QUOTED_OUTFIT",List.of(option));outfits.select(q.user(),1);outfits.markBoardsComposed(q.user(),List.of(option));
        QuotedImageContext.bind(option);
        artifacts.add(AiArtifact.transientImage(board.bytes(),"引用衣物的新搭配："+summary));
        artifacts.recordEvidence(com.example.ykdsummer.ai.model.ToolExecutionEvidence.stateChanged("compose_quoted_outfit","COMPOSED",1));
        recordSources("compose_quoted_outfit",option);
        // A newly fixed pair must not inherit another search's target query on the next message.
        jdbc.update("UPDATE fashion_visual_guide_state SET state_json=JSON_SET(state_json,'$.query',CAST(? AS JSON),'$.version',?,'$.proposals',JSON_ARRAY(),'$.conflicts',JSON_ARRAY(),'$.asked',JSON_ARRAY(),'$.resultCodes',JSON_ARRAY(),'$.anchorCode',''),request_version=? WHERE journey_id=? AND scoped_user_id=?",
            encode(new StorefrontVisualGuideService.Query("","","","","","","",false,false,"")),RecommendationPreferenceContext.current().requestId(),RecommendationPreferenceContext.current().requestId(),q.journey(),q.user());
        PipelineDiagnostics.record("QUOTED_OUTFIT_COMPOSED",Map.of("sourceRequest",q.sourceRequestId(),"items",items,"garments",option.garments(),"identity",FashionSelectedOutfitStore.identityKey(option)));
        return "已搭好："+summary+"。";
    }
    /** Only the new slot is retrieved. The fixed source never becomes a candidate pool. */
    public String searchCompanions(int limit,boolean includeSeen){
        return searchCompanions(limit,includeSeen,false);
    }
    private String searchCompanions(int limit,boolean requestedSeen,boolean trustedSeenButton){
        var task=GarmentTaskContext.current();
        if(task==null||task.conditions().garments().size()!=1)throw new IllegalArgumentException("缺少已验证的保留衣物和唯一待检索部位");
        if(retrieval==null||preferences==null||pages==null)throw new IllegalStateException("引用搭配检索暂不可用");
        // A model-generated boolean is not customer consent. Only the verified
        // current guide state or the server-validated review button can relax deduplication.
        boolean includeSeen=trustedSeenButton || hasCurrentSeenPermission(task);
        if(requestedSeen&&!includeSeen)PipelineDiagnostics.record("TASK_SEEN_PERMISSION_REJECTED",Map.of("taskId",task.taskId(),"reason","NO_CURRENT_CUSTOMER_PERMISSION"));
        var target=task.conditions().garments().getFirst();int count=Math.max(1,Math.min(limit<=0?3:limit,6));
        var requestedCount=task.query().get("outfitCount");
        if(requestedCount instanceof Number n&&n.intValue()>0&&n.intValue()<=6)count=n.intValue();
        var prefs=preferences.forUser(task.user());var rejected=preferences.excludedForUser(task.user());
        var excluded=new HashSet<String>(rejected);
        var plan=AgentSessionContext.currentRoutePlan();
        // The same persisted task already owns its exposure history. A source
        // route such as PHOTO_CONTINUE may still mean "another batch"; routing
        // labels must never reset the server's no-repeat delivery policy.
        boolean next=!task.shownCandidates().isEmpty()||plan!=null&&Set.of("MORE_OPTIONS","NEXT_BATCH","REFINE_RECOMMENDATION").contains(plan.action());
        if(next&&!includeSeen)excluded.addAll(task.shownCandidates());
        if(next&&!includeSeen)outfits.current(task.user()).ifPresent(r->r.options().forEach(o->o.garments().stream().filter(g->g.role().equals(target.role())).forEach(g->excluded.add(g.candidateCode()))));
        var anchor=task.preserved().getFirst();var previous=VisualRecommendationContext.snapshot();
        var facts=task.query().isEmpty()?(previous==null?VisualRecommendationContext.Facts.empty():previous.facts()):new VisualRecommendationContext.Facts(task.query(),null,Boolean.TRUE.equals(task.query().get("offSeason")));
        var query=task.query().isEmpty()?null:json.convertValue(task.query(),StorefrontVisualGuideService.Query.class);
        java.util.function.Predicate<FashionReferenceGarment> gate=g->target.accepts(g)&&(query==null||StorefrontVisualGuideService.exact(query.withoutPositiveColor(),g));
        List<FashionExternalCandidate> pool;
        try(var scope=VisualRecommendationContext.open(new VisualRecommendationContext.State(previous==null?Set.of():previous.overridden(),gate,query==null?(previous==null?"":previous.occasion()):query.occasion(),facts,gate))){
            var exact="EXTERNAL_CANDIDATE".equals(anchor.scope())?catalog.findByCandidateCode(anchor.candidateCode()).orElse(null):null;
            if(exact!=null&&companions!=null){
                var result=companions.qualifiedPoolForAnchor(task.user(),exact,target.category(),null,30,excluded,FashionCompanionFilters.empty(),prefs);
                pool=result.options().stream().map(FashionExternalCompanionRecommendationResult.Option::candidate).toList();
            }else{
                var result=catalog.searchForStyling(new FashionProductSearch("",target.category(),EffectiveColorContext.effective().searchColor(target.category()),"","","","",null,null,30),
                    "保留"+anchor.displayName()+"，颜色="+anchor.colorPrimary()+"，仅寻找搭配的"+target.category()+"；"+task.conditions().soft(),prefs,excluded);
                pool=result.candidates();
            }
        }
        var allowed=pool.stream().filter(c->!excluded.contains(c.candidateCode())).filter(c->retrieval.current(c,target,prefs).isPresent()).toList();
        var unique=new LinkedHashMap<String,FashionExternalCandidate>();for(var c:allowed)unique.putIfAbsent(c.imageSha256()==null||c.imageSha256().isBlank()?c.candidateCode():c.imageSha256(),c);
        var qualified=FashionColorAlternativeSelection.balance(List.copyOf(unique.values()),EffectiveColorContext.effective(),target.category(),count);
        PipelineDiagnostics.record("TASK_TARGET_RETRIEVAL",Map.of("taskId",task.taskId(),"revision",task.revision(),"target",target,"pool",pool.size(),"qualified",allowed.size(),"returned",qualified.size(),"includeSeen",includeSeen,
            "nextBatch",next,"excludedShownCount",next&&!includeSeen?task.shownCandidates().size():0));
        if(qualified.isEmpty()){
            GarmentTaskContext.noQualifiedTarget(includeSeen);
            artifacts.recordEvidence(com.example.ykdsummer.ai.model.ToolExecutionEvidence.retrievalCompleted("search_quoted_companions","NO_QUALIFIED_TARGET",0));
            return "原衣物已保留，目前没有符合条件的"+(target.role().equals("BOTTOM")?"下装":"上衣")+"。";
        }
        var options=new ArrayList<FashionSelectedOutfitStore.Option>();
        for(var c:qualified){
            var garments=new ArrayList<FashionSelectedOutfitStore.Garment>();
            for(var fixed:task.preserved())garments.add(materialize(fixed));
            garments.add(catalogGarment(c.candidateCode(),null));
            var option=new FashionSelectedOutfitStore.Option(options.size()+1,garments,String.join(" + ",garments.stream().map(FashionSelectedOutfitStore.Garment::displayName).toList()),"QUOTED_COMPANION",List.of("task="+task.taskId(),"revision="+task.revision(),"task-request="+task.sourceRequest()));
            task.verify(option);options.add(option);
        }
        var composed=boards.composeTransientAll(options);
        for(var c:qualified)if(retrieval.current(c,target,prefs).filter(g->query==null||StorefrontVisualGuideService.exact(query.withoutPositiveColor(),g)).isEmpty())throw new IllegalArgumentException("TARGET_GARMENT_MISMATCH: 商品资料已更新，请按原条件重试");
        // Recheck before any page/state is committed. A failed source/render keeps the previous selection.
        options.forEach(task::verify);
        String recommendation=StorefrontGarmentTaskStore.recommendationId();var published=task.withShown(qualified.stream().map(FashionExternalCandidate::candidateCode).toList());
        if(tasks!=null)tasks.publish(published,recommendation,options);else pages.save(task.user(),recommendation,options);
        GarmentTaskContext.bind(published);
        outfits.open(task.user(),recommendation,"QUOTED_COMPANION",options);outfits.markBoardsComposed(task.user(),options);
        for(int i=0;i<options.size();i++){var option=options.get(i);artifacts.add(AiArtifact.selectableImage(composed.get(i).bytes(),option.summary(),"",0,option.rank(),
                AiArtifact.SelectionAction.externalOutfit(recommendation,FashionExternalOutfitPageStore.optionKey(option),option.rank())));}
        artifacts.recordEvidence(com.example.ykdsummer.ai.model.ToolExecutionEvidence.retrievalCompleted("search_quoted_companions","FIXED_GARMENT_COMPANIONS",options.size()));
        for(var option:options)recordSources("search_quoted_companions",option);
        GarmentTaskContext.delivered();
        PipelineDiagnostics.record("TASK_DELIVERY_CHECK",Map.of("taskId",task.taskId(),"revision",task.revision(),"preserved",task.preserved(),"target",target,"passed",true,"recommendationId",recommendation,"count",options.size()));
        return "保留"+anchor.displayName()+"，找到 "+options.size()+" 套搭配。";
    }
    private boolean hasCurrentSeenPermission(GarmentTaskContract task){
        var scope=RecommendationPreferenceContext.current();
        if(scope==null||scope.requestId()==null||scope.requestId().isBlank()||!scope.userId().equals(task.user())||!scope.journeyId().equals(task.journey()))return false;
        var rows=jdbc.query("SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=? AND scoped_user_id=? AND request_version=?",
            (rs,n)->rs.getString(1),scope.journeyId(),scope.userId(),scope.requestId());
        if(rows==null||rows.size()!=1)return false;
        try{return seenPermissionMatches(json.readTree(rows.getFirst()),task.conditions().garments().getFirst().category());}
        catch(Exception invalid){return false;}
    }
    static boolean seenPermissionMatches(com.fasterxml.jackson.databind.JsonNode state,String targetCategory){
        if(state==null||targetCategory==null||targetCategory.isBlank())return false;
        String category=state.path("query").path("category").asText("");
        if(category.isBlank()||!FashionAttributeCatalog.sameCategoryFamily(category,targetCategory))return false;
        for(var marker:state.path("asked"))if("ALLOW_SEEN".equals(marker.asText()))return true;
        return false;
    }
    public FashionSelectedOutfitStore.Garment resolveTaskGarment(String origin,String id,boolean materialize){
        var o=RecommendationPreferenceContext.current();if(o==null)throw new IllegalArgumentException("缺少衣物作用域");
        if(QuotedImageContext.scoped())return resolve(quote(),new Item(Origin.valueOf(origin),id),materialize);
        var prior=GarmentTaskContext.available();
        if(prior!=null){
            var handles=prior.conditions().preserved();
            for(int i=0;i<handles.size();i++)if(handles.get(i).origin().equals(origin)&&handles.get(i).id().equals(id)){
                var old=prior.preserved().get(i);
                if(old.scope().equals("EXTERNAL_CANDIDATE"))return catalogGarment(old.candidateCode(),old);
                if(old.scope().equals("TEMPORARY_UPLOAD")){
                    var ref=references.find(o.userId(),old.origin().referenceId(),images).orElseThrow(()->new IllegalArgumentException("本人衣物已失效"));
                    var fresh=ownSource(o.userId(),ref);if(!GarmentTaskContract.identity(old).equals(GarmentTaskContract.identity(fresh)))throw new IllegalArgumentException("原衣物版本已变化");
                    return materialize?ownGarment(o.userId(),ref):fresh;
                }
                return wardrobeGarment(o.userId(),old.wardrobeItemId());
            }
        }
        if(origin.equals("CATALOG")){
            var s=RetainedGarmentContext.current();if(s==null)throw new IllegalArgumentException("缺少本次已选衣物来源");
            var frozen=s.garments().stream().filter(c->c.candidateCode().equals(id)).findFirst().orElseThrow(()->new IllegalArgumentException("保留商品不是本次已选衣物"));
            var current=catalog.findByCandidateCode(id).orElseThrow(()->new IllegalArgumentException("原商品不可用"));
            if(!current.imageAssetId().equals(frozen.imageAssetId())||current.imageAssetVersion()!=frozen.imageAssetVersion()||!current.imageSha256().equals(frozen.imageSha256()))throw new IllegalArgumentException("保留商品版本已变化");
            return catalogGarment(id,null);
        }
        if(origin.equals("OWN_PHOTO")){
            var ref=references.find(o.userId(),id,images).orElseThrow(()->new IllegalArgumentException("本人衣物已失效"));
            return materialize?ownGarment(o.userId(),ref):ownSource(o.userId(),ref);
        }
        if(origin.equals("WARDROBE"))return wardrobeGarment(o.userId(),Long.parseLong(id));
        throw new IllegalArgumentException("QUOTED需要本轮有效引用上下文；已确认的本人照片衣物应使用OWN_PHOTO及已验证TEMPORARY_GARMENT句柄，不能重新询问已确定的部位");
    }
    private FashionSelectedOutfitStore.Garment materialize(FashionSelectedOutfitStore.Garment g){
        if(g.scope().equals("EXTERNAL_CANDIDATE"))return catalogGarment(g.candidateCode(),g);
        if(g.scope().equals("TEMPORARY_UPLOAD")){
            String id=g.origin()==null?"":g.origin().referenceId();
            var ref=references.find(RecommendationPreferenceContext.current().userId(),id,images).orElseThrow(()->new IllegalArgumentException("原本人衣物已失效"));
            return ownGarment(RecommendationPreferenceContext.current().userId(),ref);
        }
        return wardrobeGarment(RecommendationPreferenceContext.current().userId(),g.wardrobeItemId());
    }
    private FashionSelectedOutfitStore.Garment ownSource(String user,TemporaryGarmentReferenceStore.Reference ref){
        return new FashionSelectedOutfitStore.Garment("TEMPORARY_UPLOAD",0,"",ownDisplayName(ref),role(ref.category()),ref.category(),ref.color(),user,ref.assetId(),ref.version(),
            new FashionSelectedOutfitStore.GarmentOrigin(ref.id(),"",user,ref.assetId(),ref.version(),ref.contentHash(),ref.contentHash()));
    }
    public List<com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction> taskActions(boolean empty){
        var task=GarmentTaskContext.current();if(task==null||task.conditions().garments().size()!=1)return List.of();
        if(empty&&GarmentTaskContext.zeroAfterIncludingSeen())return List.of();
        return List.of(new com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction(
                (empty?(GarmentTaskContext.zeroTarget()?"GARMENT_REVIEW|":"GARMENT_RETRY|"):"GARMENT_MORE|")+task.sourceRequest()+"|"+task.revision(),empty?(GarmentTaskContext.zeroTarget()?"包含看过的款式":"按原条件重试"):"换一批"));
    }
    public com.example.ykdsummer.localchat.LocalChatController.MessageView resumeCompanions(String request,int revision,boolean includeSeen){
        if(tasks==null)throw new IllegalStateException("衣物任务恢复不可用");
        var task=tasks.resume(request,revision);var o=RecommendationPreferenceContext.current();
        var policy=colorPolicies==null?new EffectiveColorPolicy(task.conditions().colors()):colorPolicies.apply(task.user(),task.journey(),o.requestId(),task.conditions().colors(),true,"ALL");
        var plan=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of("search_quoted_companions"),"","COMPANION_SEARCH","MORE_OPTIONS",Set.of(),List.of(),"EXTERNAL_CANDIDATE",task.conditions().garments().getFirst().role(),task.conditions(),List.of(),false,1);
        artifacts.begin(task.user());
        try(var color=EffectiveColorContext.open(policy);var query=VisualRecommendationContext.open(null);var session=AgentSessionContext.open(new AgentSessionContext.Snapshot(task.user(),"",o.requestId(),"",plan))){
            if(searchSheets!=null)searchSheets.prepare(plan,new FashionSearchPlanVerifier.Verification("REFINE",Set.of(),Set.of()),"沿用已确认任务");
            String message=searchCompanions(3,includeSeen,includeSeen);var result=artifacts.finish();
            com.example.ykdsummer.bot.service.ILinkReply reply=result.isEmpty()?new com.example.ykdsummer.bot.service.ILinkReply.Text(message):new com.example.ykdsummer.bot.service.ILinkReply.ImageBatch(
                result.stream().map(AiArtifact::bytes).toList(),message,result.stream().map(AiArtifact::description).toList(),result.stream().map(AiArtifact::selectionRank).toList(),result.stream().map(AiArtifact::selectionAction).toList());
            var view=com.example.ykdsummer.localchat.LocalChatController.view(reply);
            return new com.example.ykdsummer.localchat.LocalChatController.MessageView(view.kind(),view.text(),view.attachments(),taskActions(result.isEmpty()));
        }finally{artifacts.discard();}
    }
    public String tryOn(List<Item> items){
        var q=quote();if(tryOn==null)throw new IllegalArgumentException("试穿服务暂不可用");
        var plan=AgentSessionContext.currentRoutePlan();
        if(plan==null||!plan.generateImage()||!plan.selectedTools().contains("try_on_quoted_outfit"))throw new IllegalArgumentException("本轮没有明确的引用搭配试穿计划");
        var task=GarmentTaskContext.current();
        if(task!=null&&!task.conditions().garments().isEmpty()&&QuotedImageContext.assembled()==null&&(items==null||items.isEmpty()))
            throw new IllegalArgumentException("请先从本轮新候选里选定一套搭配，不能把原引用套装当作新检索结果试穿");
        QuotedImagePaidAuthorization.require(planner,"TRY_ON");
        if(items!=null&&!items.isEmpty())compose(items);
        var pinned=QuotedImageContext.assembled();
        if(pinned==null){compose(java.util.stream.IntStream.range(0,q.garments().size()).mapToObj(i->new Item(Origin.QUOTED,"quoted:"+i)).toList());pinned=QuotedImageContext.assembled();}
        if(pinned==null||!outfits.selected(q.user()).filter(pinned::equals).isPresent())throw new IllegalArgumentException("这次引用的搭配已变化，请重新确认");
        var receipt=tryOn.submit(q.user());artifacts.recordEvidence(com.example.ykdsummer.ai.model.ToolExecutionEvidence.taskCreated("try_on_quoted_outfit",receipt.task().status().name(),1));
        recordSources("try_on_quoted_outfit",pinned);
        PipelineDiagnostics.record("QUOTED_TRYON_SUBMITTED",Map.of("sourceRequest",q.sourceRequestId(),"task",receipt.task().taskId(),"garments",pinned.garments()));
        return "已提交这套引用搭配的试穿，完成后会回到本条消息。";
    }
    private FashionSelectedOutfitStore.Garment resolve(QuotedImageContext.Image q,Item item,boolean materialize){
        if(item==null||item.origin()==null||item.id()==null||item.id().isBlank())throw new IllegalArgumentException("衣物来源和ID不能为空");
        return switch(item.origin()){
            case QUOTED -> {
                if(!item.id().matches("quoted:(0|[1-9][0-9]?)"))throw new IllegalArgumentException("引用衣物编号无效，请先读取引用衣物");
                int index=Integer.parseInt(item.id().substring(7));if(index>=q.garments().size())throw new IllegalArgumentException("引用图没有这件衣物的原始来源");
                var g=q.garments().get(index);
                if(g.scope().equals("EXTERNAL_CANDIDATE"))yield catalogGarment(g.candidateCode(),g);
                if(g.scope().equals("TEMPORARY_UPLOAD")){
                    if(g.origin()==null||!g.origin().sourceOwner().equals(q.user()))throw new IllegalArgumentException("引用衣物不属于当前账号");
                    var own=references.find(q.user(),g.origin().referenceId(),images).orElseThrow(()->new IllegalArgumentException("引用中的本人衣物已过期，请重新上传原照片"));
                    if(!own.assetId().equals(g.origin().sourceAssetId())||own.version()!=g.origin().sourceVersion()||!own.contentHash().equals(g.origin().sourceHash()))throw new IllegalArgumentException("引用衣物版本已更新");
                    yield materialize?ownGarment(q.user(),own):g;
                }
                if(g.scope().equals("PERSONAL_WARDROBE")&&g.assetOwner().equals(q.user()))yield wardrobeGarment(q.user(),g.wardrobeItemId());
                throw new IllegalArgumentException("这张图没有可验证的原衣物来源，请引用具体单品");
            }
            case OWN_PHOTO -> {
                var ref=ownReferences(q).stream().filter(g->g.id().equals(item.id())).findFirst().orElseThrow(()->new IllegalArgumentException("这件本人衣物不属于本轮有效照片，请先查看可用衣物"));
                yield materialize?ownGarment(q.user(),ref):ownSource(q.user(),ref);
            }
            case WARDROBE -> {try{yield wardrobeGarment(q.user(),Long.parseLong(item.id()));}catch(NumberFormatException invalid){throw new IllegalArgumentException("个人衣橱ID无效");}}
            case CATALOG -> {
                if(!displayed(q,item.id()))throw new IllegalArgumentException("只能选择本次对话中已展示且版本匹配的真实商品，不能编造商品ID");
                yield catalogGarment(item.id(),null);
            }
        };
    }
    private FashionSelectedOutfitStore.Garment catalogGarment(String code,FashionSelectedOutfitStore.Garment frozen){
        var c=catalog.findByCandidateCode(code).orElseThrow(()->new IllegalArgumentException("原商品已更新或不可用，请重新选款"));
        if(frozen!=null&&!StorefrontVisualGuideService.retainedSourceMatches(c,frozen))throw new IllegalArgumentException("引用商品的图片版本已变化，请重新引用");
        if(images.find(FashionReferenceImportService.PUBLIC_ASSET_OWNER,c.imageAssetId(),c.imageAssetVersion()).isEmpty())throw new IllegalArgumentException("引用商品的原图已过期或暂不可用，请重新选款");
        return new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,c.candidateCode(),c.displayName(),role(c.categoryCode()),c.subCategoryCode(),c.colorPrimary(),FashionReferenceImportService.PUBLIC_ASSET_OWNER,c.imageAssetId(),c.imageAssetVersion());
    }
    private FashionSelectedOutfitStore.Garment wardrobeGarment(String user,long id){
        var preview=wardrobe==null?null:wardrobe.wardrobeItem(user,id).filter(FashionVisualPreviewService.WardrobePreview::hasImage).orElse(null);
        if(preview==null)throw new IllegalArgumentException("这件个人衣物不属于当前账号或图片不可用");var item=preview.item();
        return new FashionSelectedOutfitStore.Garment("PERSONAL_WARDROBE",id,"",item.displayName(),role(item.parentCategoryCode()),item.categoryCode(),item.colorPrimary(),user,preview.assetId(),preview.version());
    }
    private FashionSelectedOutfitStore.Garment ownGarment(String user,TemporaryGarmentReferenceStore.Reference ref){
        var source=images.find(user,ref.assetId(),ref.version()).filter(s->"uploaded".equals(s.source())&&s.createdAt().plus(TemporaryGarmentReferenceStore.RETENTION).isAfter(Instant.now())).orElseThrow(()->new IllegalArgumentException("本人原照片已过期，请重新上传"));
        if(preparation==null)throw preparationUnavailable("衣物单品图准备暂不可用，请稍后按原要求重试。");
        var prepared=preparation.awaitReady(user,ref,preparationWait());
        if(prepared.status()!=TemporaryGarmentCutoutPreparationService.Status.READY||prepared.imageBytes()==null)throw preparationUnavailable("这件本人衣物的单品图尚未通过外观核对，原衣物和要求已保留，请稍后按原要求重试。");
        var bytes=prepared.imageBytes();String owner=TemporaryGarmentImageOwners.cutout(user,ref.id());
        var cutout=images.saveIncomingIdempotent(owner,"引用搭配本人衣物",bytes,bytes[0]==(byte)0x89?"image/png":"image/jpeg","tryon-cutout:"+ref.id()+":"+LocalImageAssetStore.sha256(bytes));
        if(cleanup!=null)cleanup.register(owner,cutout,source.createdAt().plus(TemporaryGarmentReferenceStore.RETENTION));
        return new FashionSelectedOutfitStore.Garment("TEMPORARY_UPLOAD",0,"",ownDisplayName(ref),role(ref.category()),ref.category(),ref.color(),owner,cutout.assetId(),cutout.version(),
            new FashionSelectedOutfitStore.GarmentOrigin(ref.id(),"quoted:"+RecommendationPreferenceContext.current().requestId(),user,source.assetId(),source.version(),source.contentHash(),cutout.contentHash()));
    }
    static Duration preparationWait(){
        long remaining=AgentExecutionBudgetHolder.current().map(AgentExecutionBudget::remainingTimeMillis).orElse(Long.MAX_VALUE);
        // Keep time for final delivery; a nested wait must never refresh the turn deadline.
        return Duration.ofMillis(Math.min(90_000L,Math.max(0L,remaining-15_000L)));
    }
    private OriginalGarmentPreparationUnavailable preparationUnavailable(String message){
        var plan=AgentSessionContext.currentRoutePlan();
        if(plan!=null)plan.selectedTools().stream().filter(Set.of("search_quoted_companions","compose_quoted_outfit","try_on_quoted_outfit")::contains)
            .forEach(tool->artifacts.recordEvidence(new com.example.ykdsummer.ai.model.ToolExecutionEvidence("EXECUTION_UNAVAILABLE",tool,"ORIGINAL_GARMENT_PREPARATION_UNAVAILABLE",0)));
        return new OriginalGarmentPreparationUnavailable(message);
    }
    private List<TemporaryGarmentReferenceStore.Reference> ownReferences(QuotedImageContext.Image q){
        var allowed=q.ownGarments().stream().map(TemporaryGarmentReferenceStore.Reference::id).collect(java.util.stream.Collectors.toSet());
        return references.active(q.user(),images).stream().filter(g->QuotedImageContext.ownSource(g.assetId(),g.version())||!q.kind().equals("OWN_PHOTO")&&allowed.contains(g.id())).toList();
    }
    private boolean displayed(QuotedImageContext.Image q,String code){
        var c=catalog.findByCandidateCode(code).orElse(null);if(c==null)return false;
        if(history!=null&&history.selected(q.journey(),q.user()).stream().anyMatch(g->g.candidateCode().equals(code)&&g.imageAssetId().equals(c.imageAssetId())&&g.imageAssetVersion()==c.imageAssetVersion()))return true;
        for(var a:artifacts.artifactSnapshot())if(a.selectionAction()!=null&&code.equals(a.selectionAction().candidateId())&&c.imageAssetId().equals(a.assetId())&&c.imageAssetVersion()==a.version())return true;
        var rows=jdbc.query("SELECT payload_json FROM storefront_web_timeline WHERE journey_id=? AND role='assistant' ORDER BY id DESC",(rs,n)->rs.getString(1),q.journey());
        for(var row:rows)try{for(var a:json.readTree(row).path("attachments"))if(code.equals(a.path("selectionAction").path("candidateId").asText())){var snapshot=StorefrontCandidatePresentation.snapshot(a);if(snapshot!=null&&snapshot.matches(c))return true;}}catch(com.fasterxml.jackson.core.JsonProcessingException invalid){/* Invalid old rows cannot authorize selection. */}
        return false;
    }
    private void recordSources(String tool,FashionSelectedOutfitStore.Option option){
        var counts=option.garments().stream().collect(java.util.stream.Collectors.groupingBy(g->switch(g.scope()){
            case "EXTERNAL_CANDIDATE"->"EXTERNAL_CANDIDATE";case "TEMPORARY_UPLOAD"->"TEMPORARY_IMAGE";case "PERSONAL_WARDROBE"->"PERSONAL_WARDROBE";default->"UNKNOWN";},java.util.stream.Collectors.counting()));
        counts.forEach((source,count)->artifacts.recordEvidence(com.example.ykdsummer.ai.model.ToolExecutionEvidence.sourceVerified(tool,source,count.intValue())));
    }
    private QuotedImageContext.Image quote(){if(!QuotedImageContext.scoped())throw new IllegalArgumentException("当前没有同一账号和对话的有效引用");return QuotedImageContext.current();}
    private static String ownDisplayName(TemporaryGarmentReferenceStore.Reference ref){
        String color=com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.recognized(ref.color())?com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.label(ref.color()):"";
        String pattern=switch(ref.pattern()){case "STRIPED"->"条纹";case "PRINTED"->"印花";case "PLAID","CHECKED"->"格纹";default->"";};
        return "你的"+color+pattern+switch(role(ref.category())){case "BOTTOM"->"下装";case "OUTERWEAR"->"外套";default->"上衣";};
    }
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception invalid){throw new IllegalStateException(invalid);}}
    private static String role(String category){if(FashionAttributeCatalog.sameCategoryFamily(category,"BOTTOM"))return "BOTTOM";if(FashionAttributeCatalog.sameCategoryFamily(category,"OUTERWEAR"))return "OUTERWEAR";if(FashionAttributeCatalog.sameCategoryFamily(category,"TOP"))return "TOP";throw new IllegalArgumentException("衣物部位不明确，请确认上衣或下装");}
}
