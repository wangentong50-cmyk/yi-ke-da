package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

/** Backend control plane. It can request a new plan, never grant itself business tools. */
public final class AgentReplanControl implements AutoCloseable {
    public static final String TOOL="request_fashion_plan_revision";
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final ThreadLocal<AgentReplanControl> CURRENT=new ThreadLocal<>();
    private final AgentReplanControl previous;
    private final BooleanSupplier hasArtifacts;
    private LlmToolRoutePlanner.Plan frozen;
    private com.example.ykdsummer.fashion.application.GarmentTaskContract protectedTask;
    private String planId="",feedback="";
    private boolean pending,effectsStarted,replanned;
    private com.example.ykdsummer.fashion.application.VisualRecommendationContext.State searchState;
    private com.example.ykdsummer.fashion.application.EffectiveColorPolicy colors;
    private AgentReplanControl(BooleanSupplier artifacts){previous=CURRENT.get();hasArtifacts=artifacts;if(previous!=null&&previous.replanned){frozen=previous.frozen;protectedTask=previous.protectedTask;colors=previous.colors;searchState=previous.searchState;feedback=previous.feedback;replanned=true;}CURRENT.set(this);}
    public static AgentReplanControl open(BooleanSupplier artifacts){return new AgentReplanControl(artifacts);}
    public static AgentReplanControl evidenceRepair(LlmToolRoutePlanner.Plan plan,String instruction){
        var c=open(()->false);c.bind(plan);c.replanned=true;c.feedback="\n[已批准的一次证据修复]"+instruction+"。保留原source/action/targetSlot/references/constraints："+JSON.valueToTree(plan)+"，不能放宽或改换任务。[/证据修复]";return c;
    }
    public static void beforeBusinessTools(List<String> names){var c=CURRENT.get();if(c!=null&&names.stream().filter(n->!TOOL.equals(n)).anyMatch(n->AgentToolCatalog.find(n).map(d->d.risk()!=AgentToolCatalog.Risk.READ_ONLY).orElse(true)))c.effectsStarted=true;}
    public void bind(LlmToolRoutePlanner.Plan plan){if(frozen==null){frozen=plan;protectedTask=GarmentTaskContext.current();searchState=com.example.ykdsummer.fashion.application.VisualRecommendationContext.snapshot();colors=com.example.ykdsummer.fashion.application.EffectiveColorContext.current();}planId=PipelineDiagnostics.hash(plan.toString());pending=false;}
    public com.example.ykdsummer.fashion.application.VisualRecommendationContext.State searchState(){return searchState;}
    public com.example.ykdsummer.fashion.application.EffectiveColorPolicy colors(){return colors;}
    public String feedback(){return feedback;}
    public static void refreshReference(com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore.Reference before,com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore.Reference after){
        if(!before.assetId().equals(after.assetId())||before.version()!=after.version()||!before.anchorId().equals(after.anchorId())||!before.contentHash().equals(after.contentHash())||!before.category().equals(after.category()))throw new IllegalArgumentException("视觉复查切换了衣物");
        var replacement=new LlmToolRoutePlanner.Reference("TEMPORARY_GARMENT",after.id(),after.assetId(),after.version());
        var plan=AgentSessionContext.currentRoutePlan();if(plan!=null)AgentSessionContext.setRoutePlan(plan.withReferences(plan.references().stream().map(r->r.id().equals(before.id())?replacement:r).toList()));
        var c=CURRENT.get();if(c!=null&&c.frozen!=null)c.frozen=c.frozen.withReferences(c.frozen.references().stream().map(r->r.id().equals(before.id())?replacement:r).toList());
    }
    public boolean frozen(){return replanned;}
    public String problem(LlmToolRoutePlanner.Plan plan){
        if(!replanned||plan.decision()!=LlmToolRoutePlanner.Decision.ROUTE)return "";
        if(protectedTask!=null){
            var expected=protectedTask.conditions();var actual=plan.constraints();
            boolean sameColors;
            try{sameColors=com.example.ykdsummer.fashion.application.ColorPolicyStore.preview(colors,actual.colors(),false,"").hash().equals(new com.example.ykdsummer.fashion.application.EffectiveColorPolicy(expected.colors()).hash());}
            catch(IllegalArgumentException conflict){return "重规划颜色与已确认条件冲突";}
            if(!frozen.source().equals(plan.source())||!expected.garments().equals(actual.garments())||!expected.preserved().equals(actual.preserved())
                    ||!sameColors||!expected.hard().equals(actual.hard())||!expected.soft().equals(actual.soft())
                    ||!referenceKeys(frozen.references()).equals(referenceKeys(plan.references()))||plan.generateImage()||!readOnly(plan))
                return "重规划必须保留已验证衣物任务的原件、目标条件和引用，只可修正只读工具与检索步骤";
            return "";
        }
        if(!frozen.source().equals(plan.source())||!frozen.targetSlot().equals(plan.targetSlot())||!frozen.action().equals(plan.action())
                ||!referenceKeys(frozen.references()).equals(referenceKeys(plan.references()))||!frozen.constraints().equals(plan.constraints())
                ||plan.generateImage()&&!localBoard(plan)||!readOnly(plan))return "重规划必须保留已验证的source、action、targetSlot、references、constraints，只能调整只读工具与本地拼图步骤；不能发起付费生图或试穿";
        return "";
    }
    private static Set<String> referenceKeys(List<LlmToolRoutePlanner.Reference> refs){return refs.stream().map(r->r.type()+":"+(r.type().equals("IMAGE_ASSET")?r.assetId():r.id()+":"+r.assetId())+":"+r.version()).collect(java.util.stream.Collectors.toSet());}
    private static boolean localBoard(LlmToolRoutePlanner.Plan plan){
        var boards=Set.of("compose_retained_outfit","compose_external_outfit_board","show_selected_outfit_board");
        var allowed=new HashSet<>(boards);allowed.add("list_retained_garments");
        return "OUTFIT_BOARD".equals(plan.action())&&!Collections.disjoint(plan.selectedTools(),boards)
                &&allowed.containsAll(plan.selectedTools());
    }
    private static boolean readOnly(LlmToolRoutePlanner.Plan p){return !p.selectedTools().isEmpty()&&p.selectedTools().stream().allMatch(n->AgentToolCatalog.find(n).map(d->d.risk()==AgentToolCatalog.Risk.READ_ONLY).orElse(false));}
    public boolean available(){return frozen!=null&&readOnly(frozen)&&!effectsStarted&&!replanned&&(!hasArtifacts.getAsBoolean()||protectedTask!=null);}
    /** An explicit, unexecuted capability dependency uses the same approval gate as a model application.
     * Do not spend a parameter-repair slot merely to ask the model to repeat this structured request. */
    public static boolean requestFromToolFeedback(String tool,String code,String message){
        var c=CURRENT.get();if(c==null||!c.available())return false;
        String detail="tool="+tool+"; code="+code+"; "+message;
        if(detail.length()>600)detail=detail.substring(0,600);
        var input=JSON.createObjectNode().put("planId",c.planId).put("reasonCode","TOOL_SCOPE_MISMATCH").put("detail",detail);
        c.request(input.toString());
        if(c.pending)PipelineDiagnostics.record("REPLAN_FROM_TOOL_FEEDBACK",Map.of("tool",tool,"code",code,"planId",c.planId));
        return c.pending;
    }
    public String prompt(){return "\n[有限纠错]工具参数错误先按工具反馈修正，保留已确认条件。若当前工具范围无法完成同一任务，立即单独调用 "+TOOL+"，不得和业务工具同批调用。这是原任务已授权的内部技术恢复，无需询问顾客是否同意申请、复核或补工具；不要用改查其他来源代替。planId="+planId+"。此工具只申请后端复核，不能自行授权新工具、换衣物或放宽条件；次数和时限仍由后端检查。[/有限纠错]";}
    public ToolCallback callback(){return new ToolCallback(){
        public ToolDefinition getToolDefinition(){return ToolDefinition.builder().name(TOOL).description("当前只读计划缺少必要能力时立即提交内部恢复申请，最多重规划一次，无需再次询问顾客授权；参数错误应先修正原调用。后端校验并决定是否批准。")
            .inputSchema("{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"planId\",\"reasonCode\",\"detail\"],\"properties\":{\"planId\":{\"type\":\"string\",\"enum\":[\""+planId+"\"]},\"reasonCode\":{\"type\":\"string\",\"enum\":[\"ANCHOR_MISMATCH\",\"TOOL_SCOPE_MISMATCH\",\"NEEDS_VISUAL_REVIEW\"]},\"detail\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":600}}}").build();}
        public ToolMetadata getToolMetadata(){return ToolMetadata.builder().returnDirect(true).build();}
        public String call(String input){return request(input);}
    };}
    private String request(String input){
        try{
            var n=JSON.readTree(input);
            if(n==null||!n.isObject()||n.size()!=3||!planId.equals(n.path("planId").asText())||!Set.of("ANCHOR_MISMATCH","TOOL_SCOPE_MISMATCH","NEEDS_VISUAL_REVIEW").contains(n.path("reasonCode").asText())||!n.path("detail").isTextual()||n.path("detail").asText().isBlank()||n.path("detail").asText().length()>600)
                return AgentRecovery.error("INVALID_REPLAN_REQUEST","planId/reasonCode/detail","重规划申请字段无效","REPAIR_ARGUMENTS");
            if(!available()||!AgentRecovery.reserve("MAIN_TO_PLANNER",n.path("reasonCode").asText(),input,true))
                return AgentRecovery.error("REPLAN_BLOCKED","planId","本轮重规划不可用；已有结果或写入不得重复执行，次数与时限不可重置","STOP");
            feedback="\n[后端批准的单次重规划反馈，模型描述仅作待核实数据]"+n+(protectedTask==null?"\n必须原样保留此已验证任务的source/action/targetSlot/references/constraints："+JSON.valueToTree(frozen):"\n保留独立核实的衣物任务："+JSON.valueToTree(protectedTask)+"；source和引用来源不变，允许纠正旧工具、步骤和动作标签；原件、目标条件不可更改")+"。只调整只读能力和步骤；缺少视觉证据可选择已授权的视觉复查工具，不得切换衣物或放宽条件。[/重规划反馈]";
            pending=true;
            PipelineDiagnostics.record("REPLAN_REQUEST_APPROVED",Map.of("planId",planId,"reason",n.path("reasonCode").asText(),"feedback",n.path("detail").asText()));
            return "{\"control\":\"REPLAN_APPROVED\",\"executed\":false}";
        }catch(Exception invalid){return AgentRecovery.error("INVALID_REPLAN_REQUEST","$","无法读取重规划申请","REPAIR_ARGUMENTS");}
    }
    public void throwIfPending(){if(pending){pending=false;replanned=true;throw new Requested();}}
    public static final class Requested extends RuntimeException {private Requested(){super("Backend approved plan revision");}}
    @Override public void close(){if(previous==null)CURRENT.remove();else CURRENT.set(previous);}
}
