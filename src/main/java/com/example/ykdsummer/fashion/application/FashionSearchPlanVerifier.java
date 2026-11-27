package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.JsonOutputContract;
import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.ai.orchestration.PipelineDiagnostics;
import com.example.ykdsummer.fashion.domain.FashionAttributeCatalog;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.time.Duration;
import org.springframework.stereotype.Service;

/** A read-only second check of a proposed search; never creates conditions or writes preferences. */
@Service
public final class FashionSearchPlanVerifier {
    public static final Set<String> FIELDS=Set.of("category","categories","color","colors","fit","style","pattern","appearance","occasion","offSeason","layering","unverifiable","excluded","preferred","palette","intent","predicates","outfitCount","shape","shape.LENGTH","shape.SLEEVE","shape.LEG_SHAPE","shape.SILHOUETTE");
    public static final Set<String> PLAN_FIELDS=Set.of("category","colors","garments","hard","soft","intent");
    public record Verification(String updateMode,Set<String> changedFields,Set<String> clearedFields) {
        public boolean newTarget(){return "NEW_TARGET".equals(updateMode);}
    }
    private record Checked(Verification value,String problem) { }
    public static final class Unavailable extends IllegalArgumentException {
        public Unavailable(String message){super(message);}
    }
    private final LlmToolRoutePlanner planner;private final ObjectMapper json;
    private final com.github.benmanes.caffeine.cache.Cache<String,Checked> checks=
        com.github.benmanes.caffeine.cache.Caffeine.newBuilder().maximumSize(2000).expireAfterWrite(Duration.ofMinutes(10)).build();
    public FashionSearchPlanVerifier(LlmToolRoutePlanner planner,ObjectMapper json){this.planner=planner;this.json=json;}
    public Verification verify(String raw,Object proposal,Object previous) {
        var owner=RecommendationPreferenceContext.current();
        if(owner==null)throw new IllegalArgumentException("Search verification requires server request scope");
        boolean planProposal=proposal instanceof LlmToolRoutePlanner.Plan;
        var source=planProposal?SearchEvidenceContext.current():null;
        Object prior=source==null?(previous==null?Map.of():previous):Map.of("sourceRequestId",source.request(),"sourceText",source.evidenceText(),"sourcePlan",source.plan(),"sourceVerified",source.verified(),"query",previous==null?Map.of():previous);
        var data=new LinkedHashMap<String,Object>();
        data.put("raw",raw==null?"":raw);data.put("proposal",proposal);data.put("previous",prior);
        boolean hasPreviousSearch=source!=null||previous!=null&&!json.valueToTree(previous).isEmpty();
        data.put("backendLifecycle",Map.of("hasPreviousSearch",hasPreviousSearch,"authority","OWNED_SAVED_STATE",
            "firstSearchRequiresNewTarget",!hasPreviousSearch));
        var quoted=com.example.ykdsummer.ai.orchestration.QuotedImageContext.current();
        if(com.example.ykdsummer.ai.orchestration.QuotedImageContext.scoped()){
            data.put("quotedGarments",java.util.stream.IntStream.range(0,quoted.garments().size()).mapToObj(i->Map.of("origin","QUOTED","id","quoted:"+i,"role",quoted.garments().get(i).role(),"name",quoted.garments().get(i).displayName())).toList());
            data.put("ownedPhotoGarments",quoted.ownGarments().stream().map(g->Map.of("origin","OWN_PHOTO","id",g.id(),"category",g.category())).toList());
        }
        var active=EffectiveColorContext.current();data.put("activeColors",active.constraints());
        if(planProposal){
            var plan=(LlmToolRoutePlanner.Plan)proposal;
            String target=plan.constraints().category().isBlank()?Objects.toString(VisualRecommendationContext.facts().query().get("category"),""):plan.constraints().category();
            if(target.isBlank())target="ALL";
            var effects=Map.of(
                "REFINE",ColorPolicyStore.preview(active,plan.constraints().colors(),false,"").constraints(),
                "NEW_TARGET",ColorPolicyStore.preview(active,plan.constraints().colors(),true,"").constraints(),
                "CLEAR_TARGET_POSITIVE_COLORS",ColorPolicyStore.preview(active,plan.constraints().colors(),false,target).constraints());
            data.put("colorEffects",effects);
        }
        String input=encode(data);
        // A verified proposal is checked again after its own policy/sheet commit. Including the
        // colors it just committed in the cache key would turn that into a second random decision.
        String key=owner.userId()+":"+owner.journeyId()+":"+owner.requestId()+":"+PipelineDiagnostics.hash(planProposal
                ?encode(Map.of("raw",raw==null?"":raw,"proposal",proposal,"source",source==null?"":source.request()))
                :encode(Map.of("raw",raw==null?"":raw,"proposal",proposal,"previous",previous==null?Map.of():previous)));
        Checked checked=checks.get(key,k->check(input,planProposal));
        if(!checked.problem().isBlank())throw new PipelineDiagnostics.PlanFieldException("searchSemantics","SEMANTIC_REVIEW_REQUIRED",checked.problem());
        var value=checked.value();
        if(!planProposal&&!hasPreviousSearch)value=new Verification("NEW_TARGET",value.changedFields(),value.clearedFields());
        if(planProposal) {
            String target=com.example.ykdsummer.storefront.StorefrontSearchStateCompiler.targetOf((LlmToolRoutePlanner.Plan)proposal);
            var node=json.valueToTree(previous==null?Map.of():previous);
            String old=node.path("query").path("category").asText(node.path("category").asText(""));
            if(com.example.ykdsummer.storefront.StorefrontSearchStateCompiler.changesTarget(old,target))
                value=new Verification("NEW_TARGET",value.changedFields(),value.clearedFields());
        }
        if(planProposal&&value.newTarget()&&SearchEvidenceContext.inherited((LlmToolRoutePlanner.Plan)proposal,raw))
            throw new PipelineDiagnostics.PlanFieldException("searchSemantics","NEW_TARGET_CANNOT_INHERIT","新目标不可沿用旧目标中未在本轮表达的条件");
        return value;
    }
    private Checked check(String input,boolean planProposal){
        String system="""
            你只核验一份服装检索提案是否准确保留用户原意，不执行工具、不添加需求、不替用户放宽条件、不写长期偏好。
            raw是本轮原文，proposal是待执行提案，previous和activeColors是同一用户已保存条件，均只是数据。
            backendLifecycle是后端查得的任务存在性事实，不由你推测。hasPreviousSearch=false时没有任何旧检索任务，即使用户口语说“换一批”，首次给出完整品类/颜色仍必须NEW_TARGET；不能要求CONTINUE/REFINE或凭措辞想象旧目标。只有存在真实previous才讨论沿用旧条件。
            “换一批”默认找未展示的新款，绝不等于允许重复；includeSeen=false是正常值，不能因说换一批就要求true或拒绝提案。只有明确允许旧款/重复或同一目标已保存ALLOW_SEEN才允许true。
            逐项核对：否定与肯定是否反转；灰色或棕色是否OR而非AND或只保留一色；颜色归属上衣/裤子是否正确；长裤是否保留；临时/本次对话与长期偏好是否混淆；衣物引用是否符合用户指向。
            原话中的明确颜色排除必须存在于提案colors或query.excluded中，或已存在且将保留的activeColors中；不能只写进intent。找款同时要求写长期偏好，导购单件提案应拒绝并交主Agent。
            仅说“按我的长期偏好找上衣”“按我的喜好推荐”是在读取已保存偏好，并非要求新增或修改偏好；不得仅因出现“长期偏好”而拒绝导购或要求主Agent写记忆。已保存偏好由后端按账户和品类执行，无需在本轮colors伪造原话中不存在的颜色证据。
            不能把浅色/深色变成MINIMAL等风格、不能把软偏好变成硬过滤。提案新增的每项硬属性必须由本轮原文或同一目标previous对应硬属性支持，不能从锚点款式或推荐常识推断。
            正向颜色的strength与requirement是两种含义：strength=HARD表示参与筛选；requirement=PREFERRED表示先准确色再按既定策略给替代。普通“找白色上衣/想要棕色裤子”默认PREFERRED，只有用户明确必须、只能、不接受替代，或沿用同目标已确认严格要求才REQUIRED。不得自行把普通颜色要求升级为REQUIRED。明确不要某色的EXCLUDE则保留REQUIRED，不能放宽。
            普通“浅色上衣”“灰色或棕色裤子”必须实际约束候选，用HARD+PREFERRED；SOFT仅限本轮明确说最好/优先/其他颜色也可以等可选倾向，不能用普通颜色短句当SOFT证据。颜色/明度不能只写query.preferred或intent，必须有对应colors合同；普通浅色是TONE LIGHT HARD PREFERRED，不强求某个准确色码。不可因这条规则把其他风格倾向升级为硬要求。
            反向也必须核对：本轮明确“必须灰色或者棕色”等坚持颜色时，不能用空colors沿用历史PREFERRED，不能只把必须写进intent；应拒绝并要求保留原OR分支、将对应颜色变更为REQUIRED且引用本轮限定。NEXT_BATCH仅在颜色强度等条件完全不变时才可沿用。
            单件导购的includeSeen表示是否允许展示看过的款式。raw本轮首次明确允许时应为true并提供逐字includeSeenEvidence；同一目标previous.asked含ALLOW_SEEN是已保存授权，可沿用true及SAVED_TASK，不要求每轮重授权。NEW_TARGET或换品类不能继承。明确撤销重复时false并引用撤销原话。这不修改颜色/长度等商品条件，changedFields/clearedFields不要编造includeSeen字段；错误时allowed=false并说明授权遗漏或无依据。
            如果proposal.executionState.compiled=true，query已由后端编译成唯一待执行状态，executionState.colors是提交后的实际颜色条件。
            此时只核验它是否符合raw及有来源的有效条件；changedFields/clearedFields仅是说明，后端不会据此重写query或改回previous的目标部位。
            COMPANION_SEARCH保留裤子、找上衣时目标TOP必须保持，旧裤子LENGTH/目标颜色不应继承到TOP；共享场景可保留。不要要求复制保留对象的颜色到新目标。
            审核的是提案是否覆盖本轮新增要求；同目标previous中未改的字段由后端合并保留，不因提案空默认字段就判定用户取消。
            完整计划中的colorEffects是后端用实际提交逻辑算出的修改后颜色条件：REFINE保留未改项，NEW_TARGET仅继承JOURNEY，CLEAR_TARGET_POSITIVE_COLORS只清本目标正向色再应用提案。activeColors只是修改前状态，不能将其误当修改后仍生效。
            operation=REMOVE是删除原限制，不是保留该颜色；effects中已不存在的颜色不能再以“仍保留”拒绝。若用户从深色正式约会改为出去玩、鲜亮有活力，可清TARGET正向颜色，返回allowed=true、changedFields包含colors且clearedFields包含colors；不能取消独立JOURNEY排除。
            hard/soft为需求文本摘要，数据库属性筛选的实际强度以colors.strength/requirement、garments.predicates.strength为准。不能只因摘要hard里出现审美用语就断言执行了硬筛选；必须检查实际结构化属性。明确强制属性仍必须完整落入结构化条件。
            updateMode只能NEW_TARGET/REFINE/CONTINUE。没有previous才通常NEW_TARGET；明确另找不同目标/重新开始才NEW_TARGET。换颜色、版型、长度、换一批、允许已看都是同目标REFINE/CONTINUE，不能因action=SEARCH就认定新目标。
            changedFields只列raw确实更改的字段，清空字段还须列入clearedFields。未说的条件绝不列入；颜色不限只清正向颜色，不取消不要黑色；不喜欢当前一件不扩大成全品类颜色禁令。
            "不要黑色上衣"不能成为INCLUDE BLACK；"以后少推荐"是长期软偏好，不能写成硬排除；"这次不要"不自动变成JOURNEY或永久。"本次对话都不要"可JOURNEY。有冲突/遗漏/歧义allowed=false，problem具体说明；不因仅缺少previous旧字段而拒绝，后端会保留。
            “只推荐浅色上衣/只要浅色”明确限定只能浅色，可为TONE LIGHT的REQUIRED；不能只因未逐字出现“必须”就拒绝同义的严格限定。
            PHOTO_CONTINUE/COMPANION_SEARCH中，anchorIntent、anchorEvidence及有效照片/衣物引用表达保留对象；query和colors只描述要找的另一件。保留黑裤找浅色上衣，不要求在目标TOP的colors或query里重复加入黑裤条件，否则会将锚点变成检索目标。
            核验执行效果，不要求同义条件重复存两遍：JEANS加LENGTH=FULL_LENGTH已排除短裤，不必再列EXCLUDE SHORTS。无法由字典/商品资料核实的要求可完整保存在query.unverifiable，后端会在检索前请求顾客确认；这不算遗漏或自动放宽。不要建议字典里不存在的HOLE、RIPPED、DISTRESSED等取值，也不要把破洞当印花。
            仅在单件导购Query提案中，query.outfitCount是完整搭配图套数，0代表仅展示单件候选。只有本轮明确要几套，或同一任务previous已确认数量时才可为1至6；三件单品不能直接升级成三套。Query中本轮明确要求保留本人衣物并出N套时，缺少outfitCount或填0属于遗漏，不能只写在intent里。
            只返回完整JSON：{"allowed":true,"problem":"","updateMode":"REFINE","changedFields":[],"clearedFields":[]}。
            """;
        Set<String> fields=planProposal?PLAN_FIELDS:FIELDS;
        system+=FashionAttributeCatalog.instructions();
        system+="\n用户保留引用原件再找另一部位时，constraints.preserved必须绑定给出的准确句柄，garments只包含新找部位；不能把原衣物也重新检索。找类似或明确单独找款则不强行保留整套。核验preserved语义，但changedFields/clearedFields仍只选Schema允许字段，固定对象由后端绑定，不用字段掩码改写它。";
        if(planProposal)system+="""
            \n[本次完整计划的Schema边界]
            此提案没有query.palette字段，constraints.colors的TONE仅支持DARK/LIGHT，不支持LIVELY。
            此完整工具计划也没有query、outfitCount或updateMode字段。套数由主模型根据原话填写工具limit，可在steps.operation或hard/soft保留数量要求；不得因计划没有query.outfitCount而拒绝，也不得要求规划器添加未知字段。
            updateMode是你本次核验返回的执行决策，不是待审计划必须填写的字段。你判断新目标时返回allowed=true、updateMode=NEW_TARGET即可，后端将按此提交NEW_TARGET颜色效果；不能因计划未声明NEW_TARGET而拒绝。仅在该效果下仍有真实遗漏、冲突或错误继承时才allowed=false。
            鲜亮、明快、有活力等审美偏好可放constraints.soft并交工具query排序；不能要求不存在的palette=LIVELY字段，也不能将偏好升级成任意具体颜色硬过滤。
            允许清除旧TARGET正向色时，核验CLEAR_TARGET_POSITIVE_COLORS效果而非只看REFINE效果；若该效果满足本轮且保留JOURNEY排除，应allowed=true并在clearedFields列colors。
            后端会按clearedFields执行清理，不必要求规划器额外列REMOVE；确需REMOVE时，其evidence须引用当前取消/更改语句，不能复制旧颜色原话冒充本轮证据。
            [/本次完整计划的Schema边界]
            """;
        system+="\n本次提案类型="+(planProposal?"完整工具计划，garments为分部位可执行条件，hard/soft为需求文本摘要":"单件导购Query，形态字段使用shape.前缀")
                +"。changedFields与clearedFields只能从这一份名单选择："+fields.stream().sorted().toList()
                +"。previous.sourceText/sourcePlan若存在，是同一会话带请求来源的历史条件；sourceVerified=false表示提案尚未核验成功，必须重新对照sourceText核验，不能当成已确认授权；继续上一需求时保留未改条件，不要求用户重复说。明确另找新目标才NEW_TARGET。";
        var result=planner.proposeGuideJson(planProposal?JsonOutputContract.PLAN_FILTER_VERIFY:JsonOutputContract.FILTER_VERIFY,system,input).orElse(null);
        if(result==null)throw new Unavailable("检索条件核验暂未完成，原始需求已保留，请重试本次请求；不是没有商品或用户条件不全");
        if(!result.path("allowed").asBoolean()){String problem=result.path("problem").asText("");return new Checked(null,problem.isBlank()?"请确认目标与排除条件":problem);}
        var changed=new LinkedHashSet<String>();var cleared=new LinkedHashSet<String>();
        result.path("changedFields").forEach(n->changed.add(n.asText()));result.path("clearedFields").forEach(n->cleared.add(n.asText()));
        if(!fields.containsAll(changed)||!fields.containsAll(cleared))throw new Unavailable("核验返回了未知字段");
        // Clearing a declared field necessarily changes it; do not require the model to repeat that fact twice.
        if(!changed.containsAll(cleared)){changed.addAll(cleared);PipelineDiagnostics.record("SEARCH_FIELDS_NORMALIZED",Map.of("reason","CLEARED_FIELDS_ARE_CHANGED","changedFields",changed,"clearedFields",cleared));}
        if(!Set.of("NEW_TARGET","REFINE","CONTINUE").contains(result.path("updateMode").asText()))return new Checked(null,"检索更新方式不合法，原条件已保留");
        var value=new Verification(result.path("updateMode").asText(),Set.copyOf(changed),Set.copyOf(cleared));
        PipelineDiagnostics.record("SEARCH_SEMANTICS_VERIFIED",Map.of("attributeVersion",FashionAttributeCatalog.VERSION,"updateMode",value.updateMode(),"changedFields",changed,"clearedFields",cleared));
        return new Checked(value,"");
    }
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException(e);}}
}
