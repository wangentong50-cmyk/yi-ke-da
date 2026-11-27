package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.localchat.LocalChatController;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;

/** Candidate feedback is bound to an owned, actually shown option, never to model supplied attributes. */
@Service
@ConditionalOnProperty(prefix="app.storefront",name="enabled",havingValue="true")
public class StorefrontCandidateFeedbackService {
    private com.example.ykdsummer.ai.orchestration.AgentPlanStore plans;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setPlans(com.example.ykdsummer.ai.orchestration.AgentPlanStore value){plans=value;}
    private final StorefrontCandidateFeedbackStore store;
    private final StorefrontTurnStore turns;
    private final FashionDatasetCandidateService candidates;
    private final FashionExternalSelectionStore selections;
    private final FashionExternalCompanionRecommendationService companions;
    private final TemporaryGarmentReferenceStore temporary;
    private final LocalImageAssetStore images;
    private final FashionRecommendationPreferences preferences;
    private final FashionCoreService core;
    private final ObjectMapper json;
    private final JdbcTemplate jdbc;
    private FashionSearchContextStore searchContexts;
    private VisualMemoryPolicyStore memoryPolicies;
    private FashionSelectedOutfitStore selectedOutfits;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setSelectedOutfits(FashionSelectedOutfitStore value){selectedOutfits=value;}
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setMemoryPolicies(VisualMemoryPolicyStore value){memoryPolicies=value;}
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setSearchContexts(FashionSearchContextStore value){searchContexts=value;}
    public StorefrontCandidateFeedbackService(StorefrontCandidateFeedbackStore store,StorefrontTurnStore turns,
            FashionDatasetCandidateService candidates,FashionExternalSelectionStore selections,
            FashionExternalCompanionRecommendationService companions,TemporaryGarmentReferenceStore temporary,
            LocalImageAssetStore images,FashionRecommendationPreferences preferences,FashionCoreService core,
            ObjectMapper json,JdbcTemplate jdbc) {
        this.store=store;this.turns=turns;this.candidates=candidates;this.selections=selections;this.companions=companions;
        this.temporary=temporary;this.images=images;this.preferences=preferences;this.core=core;this.json=json;this.jdbc=jdbc;
    }
    public List<CandidateDetail> details(String journey,String user) {
        try(var scope=RecommendationPreferenceContext.open(user,journey)) {
            var prefs=preferences.forUser(user);
            Map<String,CandidateDetail> result=new LinkedHashMap<>();
            var active=latestBatch(journey,user);
            for(var turn:turns.timeline(journey)) for(var attachment:turn.path("attachments")) {
                var node=attachment.path("selectionAction");
                if(!supported(node.path("type").asText())) continue;
                SelectionAction action=json.convertValue(node,SelectionAction.class);
                if(!active.contains(action))continue;
                FashionExternalCandidate c=candidates.findByCandidateCode(action.candidateId()).orElse(null);
                if(c==null) continue;
                var attrs=new ArrayList<Attribute>();
                c=StorefrontCandidatePresentation.restore(c,StorefrontCandidatePresentation.snapshot(attachment));
                if(c==null)continue;
                final var displayed=c;
                boolean approximate=c.approximateColor();
                if(approximate)attrs.add(new Attribute("COLOR_MATCH",c.colorMatch().mode(),switch(c.colorMatch().mode()){
                    case "INTERPRETED"->"按颜色候选解释匹配";case "SAME_FAMILY"->"同色系补充";
                    case "SECONDARY"->"辅色／点缀补充";default->"近似色";}));
                attribute(attrs,"COLOR",c.colorPrimary()); attribute(attrs,"FIT",c.fitCode());
                attribute(attrs,"COLOR_TONE",FashionVisualFeatures.colorTone(c.colorPrimary()));
                c.visibleShapeFacts().forEach((k,v)->attribute(attrs,k,v));
                attribute(attrs,"PATTERN",c.patternCode());
                c.fabricAppearanceTags().forEach(v->attribute(attrs,"FABRIC_APPEARANCE",v));
                c.styleTags().stream().limit(2).forEach(v->attribute(attrs,"STYLE",v));
                String reason=prefs.stream().filter(p->"POSITIVE".equals(p.polarity()) && FashionRecommendationPreferences.matches(displayed,p))
                    .findFirst().map(p->"这件的"+label(p.dimensionCode(),p.valueCode())+"符合你已明确的偏好。")
                    .orElse("EXTERNAL_COMPANION".equals(action.type())||"TEMPORARY_EXTERNAL_CANDIDATE".equals(action.type())
                        ?"按你保留的衣服检索出的互补单品，可以先看颜色和版型是否合意。":"这件符合当前挑选类别，可以看大图后再决定。");
                if(approximate)reason=c.colorMatch().difference()+"；这是替代候选，不代表准确命中原目标颜色。";
                var colorDisplay=StorefrontCandidateColors.of(c);
                result.put(key(action)+":"+action.candidateId(),new CandidateDetail(action,attrs,reason,
                        c.fabricAppearanceTags().isEmpty()?"面料观感未确认":"目录视觉标注，仅为观感；光线可能影响判断，不代表成分或手感",
                        c.displayName(),c.colorMatch(),colorDisplay.swatches(),colorDisplay.target()));
            }
            return List.copyOf(result.values());
        }
    }
    public Map<String,Object> summary(String journey,String user) {
        var local=store.preferences(journey,user);
        var all=core.preferences(user);
        var profile=all.stream().filter(p->!"UNSCOPED_LEGACY".equals(p.scopeType())&&FashionVisualFeatures.DIMENSIONS.contains(p.dimensionCode())).toList();
        int liked=preferences.confirmedItemLikes(journey,user);
        String saved=profile.isEmpty()&&liked==0?"还没有保存到账号的偏好。":"账号已保存 "+profile.size()+" 条属性偏好"+(liked>0?"，并记住你喜欢的 "+liked+" 件衣服":"")+"。";
        String round=local.isEmpty()?"本次可点候选下方“不喜欢”来调整推荐。":"本次调整："+local.stream().map(p->
                (p.scopeCode().isBlank()?"":label("CATEGORY",p.scopeCode())+"：")+("NEGATIVE".equals(p.polarity())?"少推荐":"偏好")+label(p.dimensionCode(),p.valueCode())).distinct().limit(5).reduce((a,b)->a+"、"+b).orElse("")+"。";
        return Map.of("summary",saved+round+(all.size()>profile.size()?"旧范围或非视觉属性记录保留，暂不参与四维推荐。":""),"profileCount",profile.size(),"sessionCount",local.size(),"legacyCount",all.size()-profile.size(),"likedItemCount",liked);
    }
    public boolean canSave(String journey,String user,String id) {
        var row=store.find(journey,id,user);return row!=null&&!store.updates(row).isEmpty();
    }

    /** Resolve a whole-outfit feedback button to the selected complementary item, never the customer's anchor. */
    public Optional<SelectionAction> selectedFeedbackAction(String journey,String user) {
        var selected=temporary.selectedExternalCandidate(user);
        if(selected.isPresent()) {
            String code=selected.get().candidateCode();
            return activeBatch(journey,user).stream().filter(a->"TEMPORARY_EXTERNAL_CANDIDATE".equals(a.type())
                    && code.equals(a.candidateId())).findFirst();
        }
        var recommendation=selections.currentRecommendation(user).orElse(null);
        if(recommendation==null || recommendation.selectedRank()==null) return Optional.empty();
        return activeBatch(journey,user).stream().filter(a->recommendation.recommendationId().equals(a.recommendationId())
                && a.ordinal()==recommendation.selectedRank()).findFirst();
    }
    @Transactional
    public Result execute(String journey,String user,String requestId,Request request) {
        if(request==null) throw new IllegalArgumentException("请选择要反馈的衣服");
        String mode=request.mode()==null?"DISLIKE":request.mode();
        if("SAVE".equals(mode)||"UNDO".equals(mode)||"WITHDRAW".equals(mode)) return change(journey,user,request);
        if(!"DISLIKE".equals(mode)||request.action()==null||!supported(request.action().type()))
            throw new IllegalArgumentException("反馈操作无效");
        SelectionAction action=request.action();
        var original=ownedBatch(journey,user,action);
        var c=candidates.findByCandidateCode(action.candidateId()).orElseThrow(()->new IllegalArgumentException("这件衣服已不可用"));
        List<String> reasons=request.reasons()==null?List.of():request.reasons().stream().distinct().limit(6).toList();
        if(request.reasons()!=null&&request.reasons().size()>6)throw new IllegalArgumentException("最多选择六个反馈原因");
        if(reasons.contains("FIT_LOOSER")&&reasons.contains("FIT_CLOSER"))throw new IllegalArgumentException("请选太宽松或太修身中的一个");
        boolean targetMismatch=reasons.contains("TARGET_COLOR");
        if(targetMismatch&&(reasons.size()!=1||!Optional.ofNullable(displayedCandidate(journey,user,action)).map(FashionExternalCandidate::approximateColor).orElse(false)))
            throw new IllegalArgumentException("本次颜色不符只能用于已标明的近似款，请单独提交这项反馈");
        List<FashionPreferenceUpdate> updates=reasonPreferences(c,targetMismatch?List.of("COLOR"):reasons);
        if(plans!=null)plans.invalidateSelection(journey,user,requestId,c.candidateCode());
        if(selectedOutfits!=null&&selectedOutfits.selected(user).map(o->o.garments().stream().anyMatch(g->c.candidateCode().equals(g.candidateCode()))).orElse(false))selectedOutfits.clear(user);
        store.record(journey,requestId,user,c.candidateCode(),action,reasons,updates,original);
        if(selections.currentAnchor(user).map(a->a.candidateCode().equals(c.candidateCode())).orElse(false))selections.clear(user);
        var row=store.find(journey,requestId,user);
        // Membership is verified by the server, never by a client supplied flag.
        Integer member=jdbc.queryForObject("SELECT COUNT(*) FROM storefront_journeys WHERE id=? AND scoped_user_id=? AND principal_type='MEMBER'",Integer.class,journey,user);
        boolean remember=!targetMismatch && member!=null && member==1 && !(reasons.size()==1&&reasons.contains("NOT_MATCHING"));
        if(remember && !row.savedLongTerm()) {
            savePreferences(user, updates,journey,requestId);
            store.saved(journey,requestId,user);
        }
        if(row.replacementJson()!=null) {
            List<SelectionAction> saved=readActions(row.replacementJson());
            boolean replaced=saved.stream().anyMatch(a->original.stream().noneMatch(o->o.candidateId().equals(a.candidateId())));
            if(saved.stream().anyMatch(a->a.candidateId().equals(action.candidateId())))
                saved=bindCodes(journey,user,action.type(),saved.stream().filter(a->!a.candidateId().equals(action.candidateId())).map(SelectionAction::candidateId).toList());
            else bind(journey,user,saved);
            return result(journey,user,requestId,saved,replaced?"这件已换好，其他候选和保留的衣服没有更换。":noReplacementMessage(),remember || row.savedLongTerm(),replaced);
        }
        List<SelectionAction> replacement=replace(journey,user,action,original,updates);
        store.replacement(journey,requestId,user,replacement);
        boolean replaced=replacement.stream().anyMatch(a->original.stream().noneMatch(o->o.candidateId().equals(a.candidateId())));
        String scopeNotice=targetMismatch?"本次不再补充这种近似色，原目标颜色保留；没有记成长期不喜欢。":reasons.equals(List.of("NOT_MATCHING"))?"这次只调整搭配，不会把整套颜色或风格记成长期不喜欢。":"";
        return result(journey,user,requestId,replacement,(replaced
            ?"已按反馈换掉第 "+action.ordinal()+" 件，其他合适候选和保留的衣服继续保留。"
            :noReplacementMessage())+memoryMessage(remember,updates)+scopeNotice,remember,replaced);
    }
    public FashionExternalCandidate validatedCandidate(String journey,String user,SelectionAction action) {
        if(action==null||!supported(action.type()))throw new IllegalArgumentException("请选择当前推荐中的衣服");
        ownedBatch(journey,user,action);
        return candidates.findByCandidateCode(action.candidateId()).orElseThrow(()->new IllegalArgumentException("这件衣服已不可用"));
    }
    private static String noReplacementMessage(){return "已移除你不喜欢的这件及本批同类不合适的款式，其他合适候选继续保留。本次检索暂未找到符合条件、未展示且图片可用的同类替代，可以确认调整条件后再找。";}

    public boolean rejected(String user,String candidateCode) {return preferences.excludedForUser(user).contains(candidateCode);}

    private static String memoryMessage(boolean remember,List<FashionPreferenceUpdate> updates) {
        if(!remember) return "反馈仅用于本次体验。";
        return updates.isEmpty() ? "已在账号中记住这件不喜欢的衣服；没有推断颜色或风格偏好。"
                : "已记住"+updates.stream().map(FashionPreferenceUpdate::scopeCode).distinct().map(c->label("CATEGORY",c)).collect(java.util.stream.Collectors.joining("、"))+"的偏好；其他类别不会一起排除。可在“我的偏好”中删除，或撤回这条反馈。";
    }

    void savePreferences(String user,List<FashionPreferenceUpdate> updates,String journey,String feedbackId) {
        for(var p:updates) {
            var authoritative=core.preferences(user).stream().filter(existing->existing.scopeType().equals(p.scopeType())
                && existing.scopeCode().equals(p.scopeCode())&&existing.dimensionCode().equals(p.dimensionCode())
                && existing.valueCode().equals(p.valueCode())&&existing.polarity().equals(p.polarity())
                && Set.of("USER_DECLARED","USER_DECLARED_SOFT").contains(existing.source())).findFirst();
            if(authoritative.isPresent()){store.evidence(journey,feedbackId,authoritative.get(),p);continue;}
            core.deletePreference(user,p.scopeType(),p.scopeCode(),p.dimensionCode(),p.valueCode(),"POSITIVE".equals(p.polarity())?"NEGATIVE":"POSITIVE");
            var update=new FashionPreferenceUpdate(p.dimensionCode(),p.valueCode(),p.polarity(),p.weight(),p.confidence(),"MEMBER_CONFIRMED",p.evidence(),p.scopeType(),p.scopeCode());
            var saved=core.updatePreference(user,update);
            if(memoryPolicies!=null)memoryPolicies.reset(user,saved);
            store.evidence(journey,feedbackId,saved,update);
        }
    }
    private Result change(String journey,String user,Request request) {
        var row=store.find(journey,request.feedbackId(),user);
        if(row==null) throw new IllegalArgumentException("这条反馈不属于当前体验");
        if("WITHDRAW".equals(request.mode())) {
            store.withdraw(journey,row.id(),user);
            return new Result(row.id(),"已撤回这条反馈。其他反馈支持的账号偏好继续保留；当前候选没有更换。",List.of(),false,false);
        }
        if("SAVE".equals(request.mode())) {
            if(row.reasonsJson().contains("TARGET_COLOR"))throw new IllegalArgumentException("本次颜色不符不会保存为长期偏好，请另行明确长期喜好");
            if(!"ACTIVE".equals(row.status())) throw new IllegalArgumentException("反馈已撤销，不能保存");
            Integer member=jdbc.queryForObject("SELECT COUNT(*) FROM storefront_journeys WHERE id=? AND scoped_user_id=? AND principal_type='MEMBER'",Integer.class,journey,user);
            if(member==null||member!=1) throw new IllegalArgumentException("登录会员后才能保存长期偏好");
            var updates=store.updates(row);
            if(updates.isEmpty()) throw new IllegalArgumentException("没有具体属性原因，这次只记录单品反馈");
            if(!row.savedLongTerm()) {
                savePreferences(user,updates,journey,row.id());
                store.saved(journey,row.id(),user);
            }
            return new Result(row.id(),"已保存到你的长期偏好，下次推荐也会参考。你可在“我的偏好”里删除。",List.of(),true,true);
        }
        store.undo(journey,row.id(),user);
        var original=readActions(row.originalJson());
        var current=latestBatch(journey,user);
        String replacementKey=row.replacementJson()==null?"":readActions(row.replacementJson()).stream().findFirst().map(StorefrontCandidateFeedbackService::key).orElse("");
        // An old undo must not replace a newer recommendation or person/outfit state.
        if(!current.isEmpty() && !key(current.getFirst()).equals(replacementKey))
            return new Result(row.id(),"已撤销本次反馈，当前新候选保持不变。"+(row.savedLongTerm()?"已保存的长期偏好可在“我的偏好”中删除。":""),List.of(),row.savedLongTerm(),false);
        if(!original.isEmpty() && "TEMPORARY_EXTERNAL_CANDIDATE".equals(original.getFirst().type()))
            original=bindCodes(journey,user,original.getFirst().type(),original.stream().map(SelectionAction::candidateId).toList(),displayedCandidates(journey,user,original));
        else bind(journey,user,original);
        return result(journey,user,row.id(),original,"已撤销本次反馈并恢复刚才的候选。"+(row.savedLongTerm()?"长期偏好仍保留，可在“我的偏好”中删除。":""),row.savedLongTerm());
    }
    private List<SelectionAction> replace(String journey,String user,SelectionAction action,List<SelectionAction> original,List<FashionPreferenceUpdate> updates) {
        var current=activeBatch(journey,user);
        if(!current.isEmpty() && !key(current.getFirst()).equals(key(action)))
            throw new IllegalArgumentException("这是以前的候选，请先返回对应批次再调整");
        Set<String> shown=new HashSet<>();
        for(var t:turns.timeline(journey))for(var a:t.path("attachments"))shown.add(a.path("selectionAction").path("candidateId").asText());
        var c=candidates.findByCandidateCode(action.candidateId()).orElseThrow();
        var target=new VisualTargetConditions(com.example.ykdsummer.fashion.application.EffectiveColorContext.current()
            .projectLegacyQuery(VisualRecommendationContext.facts().query())).afterFeedback(updates);
        boolean targetApplies=target.appliesTo(c.categoryCode());
        var shownKeys=new HashSet<String>();
        for(var code:shown)candidates.findByCandidateCode(code).ifPresent(item->shownKeys.add(item.sourceLookId()+":"+item.sourceItemIndex()));
        List<FashionExternalCandidate> pool;
        try(var poolScope=VisualRecommendationContext.constrain(g->(!targetApplies||target.accepts(g))&&!shownKeys.contains(g.referenceLookId()+":"+g.itemIndex())
                && (c.subCategoryCode().isBlank()||c.subCategoryCode().startsWith("UNKNOWN")
                    || FashionPreferenceScope.category(c.subCategoryCode()).equals(FashionPreferenceScope.category(g.subCategoryCode()))),
                g->(!targetApplies||target.withoutPositiveColor().accepts(g))&&!shownKeys.contains(g.referenceLookId()+":"+g.itemIndex())
                && (c.subCategoryCode().isBlank()||c.subCategoryCode().startsWith("UNKNOWN")
                    || FashionPreferenceScope.category(c.subCategoryCode()).equals(FashionPreferenceScope.category(g.subCategoryCode()))))) {
        if("EXTERNAL_COMPANION".equals(action.type())) {
            pool=companions.recommend(user,c.categoryCode(),null,6,shown,new FashionCompanionFilters(targetApplies?target.value("color"):"",target.value("fit"),target.value("style"),target.value("pattern"),target.value("appearance"),Map.of(),Map.of())).options().stream().map(o->o.candidate()).toList();
        } else {
            String query="";
            if("TEMPORARY_EXTERNAL_CANDIDATE".equals(action.type())) {
                var batch=temporary.currentExternalBatch(user,images).orElseThrow(()->new IllegalArgumentException("原照片已失效，请重新确认照片"));
                if(!batch.sessionId().equals(action.selectionSessionId()))throw new IllegalArgumentException("候选已变化，请刷新后再试");
                query=batch.query();
            }
            var context=searchContexts==null?null:searchContexts.last(user).orElse(null);
            boolean catalog="CATALOG_CANDIDATE".equals(action.type())&&context!=null;
            boolean changeColor=updates.stream().anyMatch(p->Set.of("COLOR","COLOR_TONE").contains(p.dimensionCode()));
            boolean changeFit=updates.stream().anyMatch(p->"FIT".equals(p.dimensionCode()));
            boolean changeStyle=updates.stream().anyMatch(p->"STYLE".equals(p.dimensionCode()));
            FashionProductSearch search=new FashionProductSearch("",c.subCategoryCode().isBlank()?c.categoryCode():c.subCategoryCode(),
                    targetApplies&&!target.value("color").isBlank()?target.value("color"):catalog&&!changeColor?context.color():null,
                    catalog&&!changeStyle&&!context.styleTags().isEmpty()?context.styleTags().getFirst():null,
                    catalog&&!context.seasonTags().isEmpty()?context.seasonTags().getFirst():null,
                    catalog&&!context.occasionTags().isEmpty()?context.occasionTags().getFirst():null,
                    catalog&&!changeFit?context.fitCode():null,null,null,20,
                    catalog?context.exclusions():FashionSearchExclusions.empty());
            pool=candidates.searchWithSemanticQuery(search,
                    query,preferences.forUser(user)).candidates();
        }
        }
        var next=pool.stream().filter(x->!targetApplies||target.accepts(x)).filter(x->!shown.contains(x.candidateCode()))
            .filter(x->updates.stream().allMatch(p->{
                var fact=new FashionUserPreference(0,p.dimensionCode(),p.valueCode(),p.polarity(),p.weight(),p.confidence(),"", "",null,null,p.scopeType(),p.scopeCode(),0);
                boolean match=FashionRecommendationPreferences.matches(x,fact);
                return "NEGATIVE".equals(p.polarity())?!match:!Set.of("FIT","FIT_DIRECTION").contains(p.dimensionCode())||match;
            })).filter(x->candidates.image(x).isPresent()).findFirst().orElse(null);
        var kept=original.stream().filter(a->!a.candidateId().equals(action.candidateId()))
            .filter(a->candidates.findByCandidateCode(a.candidateId()).map(x->updates.stream().noneMatch(p->
                "NEGATIVE".equals(p.polarity())&&FashionRecommendationPreferences.matches(x,
                    new FashionUserPreference(0,p.dimensionCode(),p.valueCode(),p.polarity(),p.weight(),p.confidence(),"","",null,null,p.scopeType(),p.scopeCode(),0)))).orElse(false))
            .map(SelectionAction::candidateId).toList();
        if(next==null)return bindCodes(journey,user,action.type(),kept,displayedCandidates(journey,user,original));
        var codes=new ArrayList<String>();
        for(var old:original){if(old.candidateId().equals(action.candidateId()))codes.add(next.candidateCode());else if(kept.contains(old.candidateId()))codes.add(old.candidateId());}
        var qualified=displayedCandidates(journey,user,original);qualified.put(next.candidateCode(),next);
        return bindCodes(journey,user,action.type(),codes,qualified);
    }
    private List<SelectionAction> bindCodes(String journey,String user,String type,List<String> codes) {
        return bindCodes(journey,user,type,codes,new LinkedHashMap<>());
    }
    private List<SelectionAction> bindCodes(String journey,String user,String type,List<String> codes,Map<String,FashionExternalCandidate> qualified) {
        codes=codes.stream().filter(code->{
            var current=candidates.findByCandidateCode(code).orElse(null);if(current==null)return false;
            if(qualified.containsKey(code))return FashionCandidateSnapshot.of(qualified.get(code),"").matches(current);
            var timeline=turns.timeline(journey);
            for(int n=timeline.size()-1;n>=0;n--)for(var a:timeline.get(n).path("attachments"))
                if(code.equals(a.path("selectionAction").path("candidateId").asText()))
                    return StorefrontCandidatePresentation.restore(current,StorefrontCandidatePresentation.snapshot(a))!=null;
            return true;
        }).toList();
        if(codes.isEmpty()){selections.clearRecommendation(user);return List.of();}
        if("TEMPORARY_EXTERNAL_CANDIDATE".equals(type)) {
            var batch=temporary.currentExternalBatch(user,images).orElseThrow(()->new IllegalArgumentException("原照片已失效"));
            var items=new ArrayList<TemporaryGarmentReferenceStore.ExternalCandidate>();
            for(String code:codes) {
                var old=batch.candidates().stream().filter(c->c.candidateCode().equals(code)).findFirst().orElse(null);
                if(old!=null)items.add(old);
                else {
                    var c=qualified.getOrDefault(code,candidates.findByCandidateCode(code).orElseThrow());
                    // Keep the verified catalog asset identity: board/try-on checks it against the dataset.
                    items.add(new TemporaryGarmentReferenceStore.ExternalCandidate(code,c.displayName(),c.categoryCode(),c.subCategoryCode(),c.colorPrimary(),c.fitCode(),c.patternCode(),c.styleTags(),c.imageAssetId(),c.imageAssetVersion(),c.approximateColor()?"APPROXIMATE":batch.searchMode(),"按本次明确反馈调整",c.colorMatch()));
                }
            }
            if(!temporary.rememberExternalCandidates(user,batch.anchorReferenceId(),batch.searchMode(),batch.targetCategory(),batch.query(),batch.color(),items))throw new IllegalStateException("Could not bind replacement");
            String id=temporary.currentExternalBatch(user,images).orElseThrow().sessionId();
            var actions=new ArrayList<SelectionAction>();for(int n=0;n<codes.size();n++)actions.add(SelectionAction.temporaryExternalCandidate(id,codes.get(n),n+1));
            return actions;
        }
        String id=UUID.randomUUID().toString();var actions=new ArrayList<SelectionAction>();
        for(int n=0;n<codes.size();n++)actions.add("EXTERNAL_COMPANION".equals(type)?SelectionAction.externalCompanion(id,codes.get(n),n+1):SelectionAction.catalogCandidate(id,codes.get(n),n+1));
        bind(journey,user,actions,qualified);return actions;
    }
    private void bind(String journey,String user,List<SelectionAction> actions) {
        bind(journey,user,actions,displayedCandidates(journey,user,actions));
    }
    private void bind(String journey,String user,List<SelectionAction> actions,Map<String,FashionExternalCandidate> qualified) {
        if(actions.isEmpty()){selections.clearRecommendation(user);return;}
        if("TEMPORARY_EXTERNAL_CANDIDATE".equals(actions.getFirst().type())) {
            var current=temporary.currentExternalBatch(user,images).orElse(null);
            if(current==null)throw new IllegalArgumentException("原照片已失效");
            if(!current.sessionId().equals(actions.getFirst().selectionSessionId())) {
                // Restoring needs fresh, valid server bindings; callers use the returned new actions.
                throw new IllegalArgumentException("候选版本已变化，请返回上一批或重新选款");
            }
            return;
        }
        String anchor="EXTERNAL_COMPANION".equals(actions.getFirst().type())?selections.currentAnchor(user).map(a->a.candidateCode()).orElse(""):"";
        selections.openRecommendation(user,actions.getFirst().recommendationId(),anchor,actions.stream().map(a->new FashionExternalSelectionStore.RecommendationOption(a.ordinal(),a.candidateId(),qualified.containsKey(a.candidateId())?qualified.get(a.candidateId()).colorMatch():null)).toList());
    }
    private Result result(String journey,String user,String id,List<SelectionAction> actions,String text,boolean saved) {
        return result(journey,user,id,actions,text,saved,true);
    }
    private Result result(String journey,String user,String id,List<SelectionAction> actions,String text,boolean saved,boolean replacementFound) {
        var attachments=new ArrayList<LocalChatController.AttachmentView>();
        for(var action:actions) {
            var c=displayedCandidate(journey,user,action);if(c==null)continue;var bytes=candidates.image(c).orElseThrow();
            attachments.add(new LocalChatController.AttachmentView(c.displayLabel(),c.imageMediaType(),"data:"+c.imageMediaType()+";base64,"+Base64.getEncoder().encodeToString(bytes),action.ordinal(),action,FashionCandidateSnapshot.of(c,id)));
        }
        return new Result(id,text,attachments,saved,!text.startsWith("已撤销"),replacementFound);
    }
    private FashionExternalCandidate displayedCandidate(String journey,String user,SelectionAction action) {
        var c=candidates.findByCandidateCode(action.candidateId()).orElse(null);
        c=StorefrontCandidatePresentation.restore(turns.timeline(journey),action,c);if(c==null)return null;
        if(c.approximateColor())return c;
        FashionColorMatch match=null;
        if("TEMPORARY_EXTERNAL_CANDIDATE".equals(action.type())) {
            var batch=temporary.currentExternalBatch(user,images).orElse(null);
            if(batch!=null&&batch.sessionId().equals(action.selectionSessionId()))match=batch.candidates().stream()
                .filter(v->v.candidateCode().equals(action.candidateId())).map(TemporaryGarmentReferenceStore.ExternalCandidate::colorMatch).findFirst().orElse(null);
        } else {
            var rec=selections.currentRecommendation(user).orElse(null);
            if(rec!=null&&rec.recommendationId().equals(action.recommendationId()))match=rec.options().stream()
                .filter(v->v.candidateCode().equals(action.candidateId())).map(FashionExternalSelectionStore.RecommendationOption::colorMatch).findFirst().orElse(null);
        }
        return match==null?c:c.withColorMatch(match);
    }
    private Map<String,FashionExternalCandidate> displayedCandidates(String journey,String user,List<SelectionAction> actions) {
        var result=new LinkedHashMap<String,FashionExternalCandidate>();
        for(var a:actions){var c=displayedCandidate(journey,user,a);if(c!=null)result.put(a.candidateId(),c);}return result;
    }
    private List<SelectionAction> ownedBatch(String journey,String user,SelectionAction requested) {
        List<SelectionAction> found=List.of();
        for(var turn:turns.timeline(journey)) {
            var page=new ArrayList<SelectionAction>();
            for(var a:turn.path("attachments"))if(supported(a.path("selectionAction").path("type").asText())) {
                var action=json.convertValue(a.path("selectionAction"),SelectionAction.class);
                if(key(action).equals(key(requested)))page.add(action);
            }
            if(page.contains(requested))found=List.copyOf(page);
        }
        if(found.isEmpty())throw new IllegalArgumentException("这件衣服不属于当前体验中的候选");
        var latest=activeBatch(journey,user);
        if(!latest.isEmpty()&&!key(latest.getFirst()).equals(key(found.getFirst())))throw new IllegalArgumentException("候选已经换过，请对当前这批衣服反馈");
        return found;
    }
    /** The server-selected batch can be a deliberately restored historical batch. */
    private List<SelectionAction> activeBatch(String journey,String user) {
        var selected=temporary.selectedExternalCandidate(user).orElse(null);
        var recommendation=selections.currentRecommendation(user).orElse(null);
        if(selected==null&&recommendation==null)return latestBatch(journey,user);
        var checkpoint=selected==null?null:temporary.actionCheckpoint(user);
        String session=checkpoint==null||checkpoint.selectedExternalCandidate()==null?"":checkpoint.selectedExternalCandidate().sessionId();
        if(selected!=null&&session.isBlank())return latestBatch(journey,user);
        var result=new ArrayList<SelectionAction>();
        for(var turn:turns.timeline(journey)) {
            var page=new ArrayList<SelectionAction>();
            for(var item:turn.path("attachments")) {
                var node=item.path("selectionAction");
                if(!supported(node.path("type").asText()))continue;
                var action=json.convertValue(node,SelectionAction.class);
                if(selected!=null?session.equals(action.selectionSessionId()):
                        recommendation.recommendationId().equals(action.recommendationId()))page.add(action);
            }
            if(!page.isEmpty())result=page;
        }
        return result;
    }
    private List<SelectionAction> latestBatch(String journey,String user) {
        var result=new ArrayList<SelectionAction>();
        for(var turn:turns.timeline(journey)) {
            var page=new ArrayList<SelectionAction>();
            for(var a:turn.path("attachments"))if(supported(a.path("selectionAction").path("type").asText()))page.add(json.convertValue(a.path("selectionAction"),SelectionAction.class));
            if(!page.isEmpty())result=page;
            else if("assistant".equals(turn.path("role").asText()))for(var action:turn.path("actions")) {
                String id=action.path("id").asText();
                if(!id.startsWith("FEEDBACK_UNDO|"))continue;
                var row=store.find(journey,id.substring("FEEDBACK_UNDO|".length()),user);
                if(row!=null&&"ACTIVE".equals(row.status())&&row.replacementJson()!=null&&readActions(row.replacementJson()).isEmpty())result=new ArrayList<>();
            }
        }
        return result;
    }
    private List<SelectionAction> readActions(String value) {
        try{return json.readValue(value,json.getTypeFactory().constructCollectionType(List.class,SelectionAction.class));}catch(Exception e){throw new IllegalStateException(e);}
    }
    static List<FashionPreferenceUpdate> reasonPreferences(FashionExternalCandidate c,List<String> reasons) {
        List<FashionPreferenceUpdate> result=new ArrayList<>();
        for(String reason:reasons)switch(reason) {
            case "COLOR"->add(result,"COLOR",c.colorPrimary(),"NEGATIVE");
            case "COLOR_TONE:DARK","COLOR_TONE:LIGHT"->{String value=reason.substring(11);if(value.equals(FashionVisualFeatures.colorTone(c.colorPrimary())))add(result,"COLOR_TONE",value,"NEGATIVE");else throw new IllegalArgumentException("无法核实这件衣服的明暗属性");}
            case "FIT_LOOSER","FIT_CLOSER"->{
                if(FashionPreferenceScope.fitOrder(c.fitCode())!=Integer.MIN_VALUE) {
                    add(result,"FIT",c.fitCode(),"NEGATIVE");
                    add(result,"FIT_DIRECTION",("FIT_CLOSER".equals(reason)?"CLOSER_":"LOOSER_")+c.fitCode(),"POSITIVE");
                }
            }
            case "CATEGORY"->add(result,"CATEGORY",c.subCategoryCode(),"NEGATIVE");
            case "PATTERN"->add(result,"PATTERN",c.patternCode(),"NEGATIVE");
            case "STYLE"->{if(c.styleTags().size()==1)add(result,"STYLE",c.styleTags().getFirst(),"NEGATIVE");}
            case "NOT_MATCHING","OTHER"->{ }
            default->{
                if(reason.startsWith("STYLE:") && c.styleTags().contains(reason.substring(6)))
                    add(result,"STYLE",reason.substring(6),"NEGATIVE");
                else if(reason.startsWith("FABRIC_APPEARANCE:") && c.fabricAppearanceTags().contains(reason.substring(18)))
                    add(result,"FABRIC_APPEARANCE",reason.substring(18),"NEGATIVE");
                else if(reason.contains(":")) {
                    var parts=reason.split(":",2);
                    if(FashionVisualFeatures.SHAPE_DIMENSIONS.contains(parts[0])&&parts[1].equals(c.visibleShapeFacts().get(parts[0])))
                        add(result,parts[0],parts[1],"NEGATIVE");
                    else throw new IllegalArgumentException("反馈原因缺少可见属性证据");
                }
                else throw new IllegalArgumentException("反馈原因无效");
            }
        }
        // A precise subtype is mandatory. Unknown legacy taxonomy cannot create a global preference.
        if(c.subCategoryCode()==null || c.subCategoryCode().isBlank() || c.subCategoryCode().startsWith("UNKNOWN")) return List.of();
        return result.stream().map(p->p.inCategory(c.subCategoryCode())).toList();
    }
    private static void add(List<FashionPreferenceUpdate> target,String dimension,String value,String polarity) {
        if(value==null||value.isBlank()||Set.of("UNKNOWN","UNSPECIFIED","NOT_APPLICABLE").contains(value))return;
        target.add(new FashionPreferenceUpdate(dimension,value,polarity,BigDecimal.ONE,new BigDecimal("0.90"),"CURRENT_JOURNEY","用户明确选择此属性原因"));
    }
    static boolean supported(String type){return Set.of("CATALOG_CANDIDATE","EXTERNAL_COMPANION","TEMPORARY_EXTERNAL_CANDIDATE").contains(type);}
    static String key(SelectionAction a){return a.type()+":"+a.recommendationId()+":"+a.selectionSessionId();}
    private static void attribute(List<Attribute> list,String dimension,String value){if(value!=null&&!value.isBlank()&&!"UNKNOWN".equals(value))list.add(new Attribute(dimension,value,label(dimension,value)));}
    public static String label(String dimension,String value){
        if("FIT_DIRECTION".equals(dimension)) return value.startsWith("CLOSER_")?"比之前更合身一些":"比之前更宽松一些";
        if("LENGTH".equals(dimension)&&"REGULAR".equals(value))return "常规长度";
        if("LENGTH".equals(dimension)&&"FULL_LENGTH".equals(value))return "长裤长度";
        return switch(value){
        case "BLACK"->"黑色";case "WHITE"->"白色";case "OFF_WHITE","CREAM"->"米白";case "GRAY","GREY"->"灰色";
        case "LIGHT_GRAY"->"浅灰色";case "DARK_GRAY","CHARCOAL"->"深灰色";case "BLUE_GRAY"->"蓝灰色";
        case "LIGHT_BLUE"->"浅蓝色";case "DENIM_BLUE"->"牛仔蓝";case "IVORY"->"象牙白";case "PURPLE"->"紫色";
        case "KHAKI","LIGHT_KHAKI"->"卡其色";case "CAMEL"->"驼色";case "DARK_BROWN"->"深棕色";case "ORANGE"->"橙色";
        case "BLUE"->"蓝色";case "NAVY","DARK_BLUE"->"深蓝";case "BEIGE"->"米色";case "BROWN"->"棕色";case "PINK"->"粉色";
        case "GREEN"->"绿色";case "RED"->"红色";case "YELLOW"->"黄色";case "RELAXED","LOOSE","OVERSIZED"->"宽松版型";
        case "REGULAR"->"常规版型";case "SLIM","FITTED"->"修身版型";case "SOLID"->"纯色";case "STRIPED"->"条纹";
        case "STRAIGHT"->"直筒版型";case "WIDE_LEG"->"阔腿版型";case "TAPERED"->"锥形版型";case "BAGGY"->"宽腿版型";
        case "GRAPHIC","PRINTED","PRINT"->"印花";case "CHECKED","PLAID"->"格纹";case "CAMOUFLAGE"->"迷彩";
        case "LETTER"->"字母图案";case "COLOR_BLOCK"->"拼色";case "TEXTURED"->"纹理";
        case "STREET"->"街头风";case "PREPPY"->"学院风";case "ATHLEISURE"->"运动休闲";
        case "WORKWEAR","UTILITY"->"工装风";case "RETRO","VINTAGE"->"复古风";case "SPORT","SPORTY"->"运动风";
        case "FORMAL"->"正式风";case "BUSINESS"->"商务风";case "ROMANTIC"->"浪漫风";case "ELEGANT"->"优雅风";
        case "COMMUTER"->"通勤风";case "MINIMAL","MINIMALIST"->"简约风";case "CASUAL"->"休闲风";
        case "TOP"->"上衣";case "BOTTOM"->"下装";case "POLO","POLO_SHIRT"->"Polo衫";case "T_SHIRT"->"T恤";
        case "SHIRT"->"衬衫";case "HOODIE"->"连帽卫衣";case "JEANS"->"牛仔裤";case "TROUSERS"->"西裤";case "PANTS"->"长裤";
        case "VEST"->"马甲";case "JACKET"->"夹克";case "KNITWEAR","SWEATER"->"针织衫";case "SWEATSHIRT"->"卫衣";
        case "CARGO_PANTS"->"工装裤";case "CASUAL_PANTS"->"休闲裤";case "SWEATPANTS"->"运动裤";
        case "OUTERWEAR"->"外套";case "COAT"->"大衣";case "SKIRT"->"半身裙";case "DRESS"->"连衣裙";
        case "SPRING"->"春季";case "SUMMER"->"夏季";case "AUTUMN"->"秋季";case "WINTER"->"冬季";case "ALL_SEASON"->"四季";
        case "DAILY"->"日常";case "COMMUTE"->"通勤";case "DATE"->"约会";case "TRAVEL"->"旅行";case "OUTDOOR"->"STYLE".equals(dimension)?"户外风":"户外";
        case "SHORTS"->"短裤";case "COTTON"->"棉";case "DENIM"->"牛仔材质";case "LINEN"->"亚麻";
        case "MATTE"->"哑光观感";case "GLOSSY"->"亮面观感";case "COARSE_TEXTURE"->"粗纹观感";
        case "SMOOTH"->"平整纹理";case "STRUCTURED"->"挺括观感";case "DRAPED"->"垂坠观感";
        case "DENIM_LOOK"->"牛仔观感";case "KNIT_LOOK"->"针织观感";case "RIBBED"->"罗纹观感";case "SHEER_LOOK"->"透薄观感";
        case "WOVEN_LOOK"->"织纹观感";case "SLIGHT_GLOSS"->"微光泽观感";
        case "LONG","LONG_LENGTH","FULL_LENGTH"->"长款";case "SHORT","SHORT_LENGTH","CROPPED"->"短款";
        case "SHORT_SLEEVE"->"短袖";case "LONG_SLEEVE"->"长袖";case "SLEEVELESS"->"无袖";
        case "ANKLE_LENGTH"->"九分长度";case "KNEE_LENGTH"->"及膝长度";
        case "SHORTS_LENGTH"->"短裤长度";case "H_LINE"->"直线轮廓";case "A_LINE"->"下摆展开";
        case "FLARE"->"下摆或裤脚展开";case "BOXY"->"方正轮廓";
        case "DARK"->"深色观感";case "LIGHT"->"浅色观感";
        default->switch(dimension){case "COLOR"->FashionColorTaxonomy.recognized(value)?FashionColorTaxonomy.label(value):"其他颜色";case "STYLE"->"其他风格";case "FIT"->"其他版型";case "PATTERN"->"其他图案";case "CATEGORY"->"其他款式";case "MATERIAL"->"其他材质";default->"其他偏好";};};}
    public record Request(String mode,SelectionAction action,List<String> reasons,String feedbackId) { }
    public record Result(String feedbackId,String message,List<LocalChatController.AttachmentView> attachments,boolean savedLongTerm,boolean active,boolean replacementFound) {
        public Result(String feedbackId,String message,List<LocalChatController.AttachmentView> attachments,boolean savedLongTerm,boolean active){this(feedbackId,message,attachments,savedLongTerm,active,true);}
    }
    public record Attribute(String dimension,String value,String label) { }
    public record CandidateDetail(SelectionAction action,List<Attribute> attributes,String explanation,String materialNotice,String displayName,FashionColorMatch colorMatch,List<StorefrontCandidateColors.Swatch> colorSwatches,StorefrontCandidateColors.Swatch targetSwatch) {
        public CandidateDetail(SelectionAction action,List<Attribute> attributes,String explanation,String materialNotice,String displayName,FashionColorMatch colorMatch){this(action,attributes,explanation,materialNotice,displayName,colorMatch,List.of(),null);}
    }
}
