package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.AgentRunStore;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * Read-only recovery guidance for a fashion Agent run interrupted by a timeout
 * or provider failure. It never invokes a child or write tool.
 */
@Service
public final class FashionAgentRunRecovery {
    private final AgentRunStore runs;
    private LlmToolRoutePlanner semanticPlanner;
    @Autowired(required=false)
    void setSemanticPlanner(LlmToolRoutePlanner value){semanticPlanner=value;}

    @Autowired
    public FashionAgentRunRecovery(ObjectProvider<AgentRunStore> stores) {
        this(stores == null ? AgentRunStore.noop() : stores.getIfAvailable(AgentRunStore::noop));
    }

    public FashionAgentRunRecovery(AgentRunStore runs) {
        this.runs = runs == null ? AgentRunStore.noop() : runs;
    }

    public Optional<String> recover(String userId, String prompt) {
        return decide(userId, prompt).map(RecoveryDecision::message);
    }

    /**
     * Classifies an interrupted run without executing it. This is deliberately
     * a decision record rather than a replay command: the caller can route a
     * read-only run back through planning, but a possible business side effect
     * must first be checked through its authoritative receipt/status API.
     */
    public Optional<RecoveryDecision> decide(String userId, String prompt) {
        if(userId==null||userId.isBlank()||prompt==null||prompt.isBlank()||semanticPlanner==null)return Optional.empty();
        // Storefront continuation is owned by the exact journey's plan/context, not a user-wide legacy run.
        if(userId.startsWith("storefront:"))return Optional.empty();
        try {
            var run=runs.findLatestUnfinished(userId);
            if(run.isEmpty())return Optional.empty();
            String data=new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(java.util.Map.of(
                    "message",prompt,"currentGoal",run.get().goalSummary(),"stage",run.get().stage(),"status",run.get().status()));
            var proposal=semanticPlanner.proposeGuideJson(JsonOutputContract.RECOVERY,"""
                    只判断用户是否继续或查询当前失败的穿搭任务。结合message及currentGoal；
                    新目标、历史检索、偏好操作、天气和提醒等独立需求返回OTHER，不被旧任务抢占。
                    只返回JSON：{"action":"CONTINUE_PLAN|STATUS_PLAN|OTHER","confidence":0.0}。
                    不执行工具，不自行判断写入已经成功，不返回其他用户或任务编号。
                    """,data);
            if(proposal.isEmpty()||proposal.get().path("confidence").asDouble()<.90)return Optional.empty();
            return decideForAction(userId,proposal.get().path("action").asText());
        }catch(Exception unavailable){return Optional.empty();}
    }

    /** Accepts an already interpreted semantic action, not customer wording. */
    public Optional<RecoveryDecision> decideForAction(String userId,String action) {
        if(!isContinuation(action)||userId==null||userId.isBlank())return Optional.empty();
        try {
            Optional<AgentRunStore.Run> latest = runs.findLatestUnfinished(userId);
            if (latest.isEmpty()) return Optional.empty();
            AgentRunStore.Run run = latest.get();
            int claimedVersion = Math.max(1, run.taskVersion()) + 1;
            if (!runs.claimRecovery(userId, run.runId(), run.taskVersion())) return Optional.empty();
            try {
                List<AgentRunStore.Step> steps = runs.findSteps(userId, run.runId());
                RecoveryDecision result = decision(run, steps);
                // The claim only protects classification. It is not a long-lived
                // lock. Release it before returning so the next user message can
                // perform another bounded receipt check or read-only replan.
                runs.releaseRecovery(userId, run.runId(), "FAILED", result.kind().name(), claimedVersion);
                return Optional.of(result);
            } catch (RuntimeException failure) {
                // Do not strand the run in RECOVERING when the ledger read fails.
                // The CAS release also avoids overwriting a newer worker's state.
                runs.releaseRecovery(userId, run.runId(), "FAILED", "RECOVERY_CHECK_FAILED", claimedVersion);
                return Optional.empty();
            }
        } catch (RuntimeException ignored) {
            // A recovery ledger outage must not prevent the normal Agent route.
            return Optional.empty();
        }
    }

    static boolean isContinuation(String action) {
        return Set.of("CONTINUE_PLAN","STATUS_PLAN").contains(action==null?"":action);
    }

    private static RecoveryDecision decision(AgentRunStore.Run run, List<AgentRunStore.Step> steps) {
        List<AgentRunStore.Step> safeSteps = steps == null ? List.of() : steps;
        Set<String> candidateRefs = new LinkedHashSet<>();
        addRefs(candidateRefs, run.targetRefs());
        candidateRefs.addAll(collectRefs(safeSteps, true));
        Set<String> evidenceIds = collectRefs(safeSteps, false);
        boolean receiptLookupRequired = requiresAuthoritativeLookup(run, safeSteps);
        RecoveryDecision.Kind kind = receiptLookupRequired
                ? RecoveryDecision.Kind.RECEIPT_LOOKUP_REQUIRED
                : safeSteps.isEmpty()
                        ? RecoveryDecision.Kind.CLARIFICATION_REQUIRED
                        : RecoveryDecision.Kind.READ_ONLY_REPLAN;
        return new RecoveryDecision(
                kind,
                run.runId(),
                safe(run.status()),
                safe(run.stage()),
                List.copyOf(candidateRefs),
                List.copyOf(evidenceIds),
                false,
                receiptLookupRequired,
                message(run, safeSteps, kind));
    }

    private static String message(
            AgentRunStore.Run run,
            List<AgentRunStore.Step> steps,
            RecoveryDecision.Kind kind
    ) {
        String status = safe(run.status());
        String stage = safe(run.stage());
        boolean expired = run.deadline().isBefore(Instant.now());
        String reason = expired ? "已超过本次运行截止时间" : "运行没有进入完成状态";
        String stepSummary = steps == null || steps.isEmpty()
                ? "暂未留下可用的子步骤记录"
                : "已记录 " + Math.min(steps.size(), 32) + " 个阶段记录";
        String nextAction = switch (kind) {
            case RECEIPT_LOOKUP_REQUIRED ->
                    "这类任务可能产生业务副作用，请先查询原 operation_id 的业务回执或领域状态；没有成功回执时也不会直接重放写操作。";
            case READ_ONLY_REPLAN ->
                    "这是只读检索/搭配链路，可以基于已记录的候选和证据重新规划；如上下文存在原 operation_id，仍以业务回执为准，不会把账本本身当作写入成功凭证。";
            case CLARIFICATION_REQUIRED ->
                    "目前缺少足够的子步骤和业务凭证，不能猜测上次做到了哪一步；请补充衣物、版本或 operation_id。";
        };
        return "上一次搭配任务" + reason + "，当前状态为「" + status + "」，停在「" + stage + "」阶段；"
                + stepSummary + "。任务版本为 v" + Math.max(1, run.taskVersion())
                + (run.pendingAction().isBlank() ? "" : "，记录的下一动作是「" + run.pendingAction() + "」")
                + "。这条账本只记录流程状态，不等于业务成功，不能据此判断衣物已经入库。" + nextAction
                + "如需继续，系统会先读取可验证的候选、回执和历史，再决定下一步，也不会直接重复写入。";
    }

    private static boolean requiresAuthoritativeLookup(
            AgentRunStore.Run run,
            List<AgentRunStore.Step> steps
    ) {
        if (Set.of("WARDROBE_INTAKE","WARDROBE_DRAFT_REVIEW","SELECT_OUTFIT","TRY_ON",
                "TRY_ON_SELECTED_OUTFIT","TRY_ON_TEMPORARY_OUTFIT","GENERATE_CONCEPT_IMAGE",
                "ADD_WARDROBE","CONFIRM_WARDROBE","DELETE_WARDROBE","EDIT_IMAGE").contains(safe(run.intent()).toUpperCase(Locale.ROOT))) {
            return true;
        }
        return steps.stream().anyMatch(step -> Set.of("WRITE","SIDE_EFFECT","WRITE_TIMEOUT","TOOL_RESULT_UNKNOWN","SUBMIT_FAILED")
                .contains(safe(step.errorCode()).toUpperCase(Locale.ROOT)));
    }

    private static Set<String> collectRefs(List<AgentRunStore.Step> steps, boolean candidates) {
        Set<String> result = new LinkedHashSet<>();
        if (steps == null) return result;
        for (AgentRunStore.Step step : steps) {
            List<String> refs = candidates ? step.candidateRefs() : step.evidenceIds();
            if (refs == null) continue;
            for (String ref : refs) {
                if (ref != null && !ref.isBlank()) {
                    result.add(ref.strip());
                    if (result.size() >= 32) return result;
                }
            }
        }
        return result;
    }

    private static void addRefs(Set<String> result, List<String> refs) {
        if (refs == null) return;
        for (String ref : refs) {
            if (ref != null && !ref.isBlank()) {
                result.add(ref.strip());
                if (result.size() >= 32) return;
            }
        }
    }

    private static boolean containsAny(String value, String... needles) {
        String normalized = value == null ? "" : value.toUpperCase(Locale.ROOT);
        for (String needle : needles) {
            if (normalized.contains(needle)) return true;
        }
        return false;
    }

    private static String safe(String value) {
        return value == null || value.isBlank() ? "未知" : value.strip();
    }

    /** Bounded, user-scoped recovery result for routing and observability. */
    public record RecoveryDecision(
            Kind kind,
            String runId,
            String status,
            String stage,
            List<String> candidateRefs,
            List<String> evidenceIds,
            boolean automaticReplayAllowed,
            boolean receiptLookupRequired,
            String message
    ) {
        public enum Kind {
            RECEIPT_LOOKUP_REQUIRED,
            READ_ONLY_REPLAN,
            CLARIFICATION_REQUIRED
        }

        public RecoveryDecision {
            if (kind == null) throw new IllegalArgumentException("kind is required");
            runId = runId == null ? "" : runId.strip();
            status = status == null ? "" : status.strip();
            stage = stage == null ? "" : stage.strip();
            candidateRefs = bounded(candidateRefs);
            evidenceIds = bounded(evidenceIds);
            message = message == null ? "" : message.strip();
            // This component is a classifier only. Replay is intentionally
            // false even when the read-only route is safe to re-plan.
            automaticReplayAllowed = false;
            receiptLookupRequired = receiptLookupRequired || kind == Kind.RECEIPT_LOOKUP_REQUIRED;
        }

        private static List<String> bounded(List<String> values) {
            if (values == null || values.isEmpty()) return List.of();
            return values.stream().filter(value -> value != null && !value.isBlank())
                    .map(String::strip).limit(32).toList();
        }
    }
}
