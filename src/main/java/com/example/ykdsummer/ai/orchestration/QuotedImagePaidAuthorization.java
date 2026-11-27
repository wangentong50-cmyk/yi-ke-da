package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.ai.service.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;

/** A tool's own generated prompt is never evidence that the customer authorized a paid effect. */
public final class QuotedImagePaidAuthorization {
    private QuotedImagePaidAuthorization() { }
    public static void require(LlmToolRoutePlanner planner,String operation){
        var q=QuotedImageContext.current();if(q==null)return;
        if(!QuotedImageContext.scoped()||planner==null)throw new IllegalArgumentException("本轮引用的付费操作授权暂不可核验，任务未提交");
        String data;try{data=new ObjectMapper().writeValueAsString(Map.of("message",q.prompt(),"operation",operation));}catch(Exception invalid){throw new IllegalStateException(invalid);}
        var checked=planner.proposeGuideJson(JsonOutputContract.QUOTED_PAID_ACTION,"""
            只核验顾客本轮原话是否明确授权operation对应付费操作，不根据工具自己拟写的提示词或历史推断。
            TRY_ON仅指明确要求试穿到本人身上/看穿上效果；EDIT_IMAGE指明确要求修改、重绘引用图片的画面；
            GENERATE_IMAGE指明确要求生成新图片；RETRY_IMAGE指明确要求重试/重新生成失败图片。
            仅搭配、拼图、选款、找相似、解释、询问能不能做到或只引用图片均不授权付费生成。
            区分“找红色裤子”与“把图片里的裤子改成红色”。否定、转述和假设都不算授权。
            输出allowed与evidence；允许时evidence必须逐字摘自本轮原话。
            """,data).orElse(null);
        if(checked==null||!checked.path("allowed").asBoolean()||checked.path("evidence").asText().isBlank()||!q.prompt().contains(checked.path("evidence").asText()))
            throw new IllegalArgumentException("这次先保留引用和搭配。需要试穿或生成图片时，请明确说明，任务尚未提交");
    }
}
