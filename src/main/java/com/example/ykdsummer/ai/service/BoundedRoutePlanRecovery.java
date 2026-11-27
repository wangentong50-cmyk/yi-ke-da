package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder;
import com.example.ykdsummer.ai.model.ConversationMessage;
import java.util.List;
import java.util.Optional;
import org.springframework.ai.tool.ToolCallback;

/** Shared bounded parse/color-repair path for first plans and replans. Does not reset budgets,
 * widen tool authority, execute tools, or replay side effects. */
final class BoundedRoutePlanRecovery {
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(BoundedRoutePlanRecovery.class);
    enum Phase { INITIAL, REPLAN }
    private BoundedRoutePlanRecovery() { }
    static Optional<LlmToolRoutePlanner.Plan> plan(LlmToolRoutePlanner planner,String raw,String prompt,
            List<ConversationMessage> history,List<ToolCallback> callbacks,int imageCount,Phase phase) {
        LlmToolRoutePlanner.Plan llmPlan=null;
        String parsingRepair="";
        for (int attempt = 1; attempt <= 3 && llmPlan == null; attempt++) {
                if(attempt>1&&!com.example.ykdsummer.ai.orchestration.AgentRecovery.reserve("PLANNER",phase==Phase.INITIAL?"INVALID_STRUCTURE":"INVALID_STRUCTURE_REPLAN",parsingRepair,false))break;
                if(attempt>1&&planner.hasColorRepair()){
                    llmPlan=planner.repairLastColors(raw,callbacks).orElse(null);
                }else{
                    if (!AgentExecutionBudgetHolder.tryReserveModelRequest()) break;
                    llmPlan = planner.plan(
                            raw, prompt+parsingRepair, history, callbacks, imageCount).orElse(null);
                }
                if (llmPlan == null && attempt < 3) {
                    String problem=planner.lastRejection();
                    parsingRepair=planner.hasColorRepair()?"颜色定点修复："+problem+"；原计划其他字段和颜色条件数保持不变。":"\n[上一计划结构校验反馈，仅用于修复]"+problem+"。重新输出完整计划，逐项修正指定字段。颜色使用完整13字段合同，合法色码及正确SHADE/FAMILY/TONE；任选颜色用anyOfGroup。鲜亮、多巴胺、有活力等审美不能写成PALETTE谓词或STYLE=LIVELY；完整计划没有query.palette，应保留为constraints.soft的原文偏好，不新增不存在的枚举，也不删除用户偏好。不得删除用户明确的部位/颜色/排除要求来通过检查。确有歧义时CLARIFY、tools=[]，仍保留原话。[/校验反馈]";
                    com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("PLAN_REPAIR",java.util.Map.of("phase",phase.name(),"attempt",attempt+1,"reason",problem,"scope",planner.hasColorRepair()?"COLORS_ONLY":"PLAN_STRUCTURE","feedback",parsingRepair));
                    log.warn("LLM RoutePlan unavailable; bounded repair attempt={} colorsOnly={}",attempt+1,planner.hasColorRepair());
                }
            }
        return Optional.ofNullable(llmPlan);
    }
}
