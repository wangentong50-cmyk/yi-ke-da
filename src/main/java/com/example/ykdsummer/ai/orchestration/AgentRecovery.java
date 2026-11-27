package com.example.ykdsummer.ai.orchestration;

import java.util.Map;

/** One correction protocol; no replay of an unchanged invalid proposal. */
public final class AgentRecovery {
    private AgentRecovery() { }
    public static boolean reserve(String layer,String code,Object rejected,boolean replan){
        String detail=String.valueOf(rejected);
        boolean allowed=AgentExecutionBudgetHolder.current().map(b->b.tryReserveCorrection(layer,code,detail,replan)).orElse(false);
        if(!allowed)PipelineDiagnostics.record("RECOVERY_STOPPED",Map.of("layer",layer,"code",code,"fingerprint",PipelineDiagnostics.hash(detail),"reason","LIMIT_DUPLICATE_OR_DEADLINE"));
        return allowed;
    }
    public static String error(String code,String path,String message,String recovery){
        return new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("error",code).put("path",path)
            .put("message",message).put("recovery",recovery).put("executed",false)
            .put("instruction","保留本轮已确认的衣物和筛选条件；参数错误不代表没有商品，不得自行放宽条件").toString();
    }
    public static String stopped(){return "这次自动纠正尚未完成，已保留你的衣服和筛选条件，可以按原条件重试。";}
}
