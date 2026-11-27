package com.example.ykdsummer.ai.orchestration;

import java.util.List;

/** Backend error codes select bounded actions. Untrusted error prose never grants authority. */
public record AgentRecoveryHint(Code code,List<Action> allowedActions,int remainingAttempts,
        boolean requiresUserInput,String message) {
    public enum Code { READ_TIMEOUT, RESULT_UNKNOWN, RECEIPT_RUNNING, RECEIPT_FAILED,
        STALE_REFERENCE, PHOTO_REQUIRED, AUTHENTICATION_FAILED, BUDGET_EXHAUSTED, CANCELLED }
    public enum Action { RETRY_READ, LOOKUP_RECEIPT, WAIT_RECEIPT, REFRESH_REFERENCE,
        ASK_PHOTO, CONFIRM_RETRY, REPLAN, STOP }
    public AgentRecoveryHint {
        if(code==null)throw new IllegalArgumentException("Recovery code is required");
        allowedActions=List.copyOf(allowedActions);
        remainingAttempts=Math.max(0,Math.min(2,remainingAttempts));
    }
    public static AgentRecoveryHint forCode(Code code,int usedAttempts) {
        int remaining=Math.max(0,2-usedAttempts);
        return switch(code) {
            case READ_TIMEOUT -> new AgentRecoveryHint(code,remaining>0?List.of(Action.RETRY_READ):List.of(Action.STOP),remaining,false,"检索暂时没有响应，已保留选款和条件。");
            case RESULT_UNKNOWN -> new AgentRecoveryHint(code,List.of(Action.LOOKUP_RECEIPT),0,false,"正在核实上次任务结果，不会重复提交生成。");
            case RECEIPT_RUNNING -> new AgentRecoveryHint(code,List.of(Action.WAIT_RECEIPT),0,false,"图片任务仍在处理，完成后会回到这段对话。");
            case RECEIPT_FAILED -> new AgentRecoveryHint(code,List.of(Action.CONFIRM_RETRY,Action.REPLAN),0,true,"这次图片任务未完成，选款已保留，可以确认重试或调整搭配。");
            case STALE_REFERENCE -> new AgentRecoveryHint(code,List.of(Action.REFRESH_REFERENCE),0,true,"选款或照片已变化，请确认当前要使用的版本。");
            case PHOTO_REQUIRED -> new AgentRecoveryHint(code,List.of(Action.ASK_PHOTO),0,true,"选款已保留，请补充清晰的人物照片后继续。");
            case AUTHENTICATION_FAILED -> new AgentRecoveryHint(code,List.of(Action.STOP),0,false,"服务配置暂不可用，任务已保留。");
            case BUDGET_EXHAUSTED -> new AgentRecoveryHint(code,List.of(Action.STOP),0,true,"本次处理已达到预算，进度已保存，请调整目标后继续。");
            case CANCELLED -> new AgentRecoveryHint(code,List.of(Action.STOP),0,false,"已停止旧目标，后续结果不会覆盖当前搭配。");
        };
    }
}
