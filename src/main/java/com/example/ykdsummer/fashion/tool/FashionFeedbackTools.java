package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.tool.AiTool;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionCoreService;
import com.example.ykdsummer.fashion.application.FashionSearchContext;
import com.example.ykdsummer.fashion.application.FashionSearchContextStore;
import com.example.ykdsummer.fashion.application.FashionSearchFeedbackRecorder;
import com.example.ykdsummer.fashion.application.FashionSearchFeedbackEvent;
import com.example.ykdsummer.fashion.domain.FashionPreferenceUpdate;
import java.math.BigDecimal;
import java.util.Locale;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Records explicit search satisfaction and optional long-term style preference evidence. */
@Component
public class FashionFeedbackTools implements AiTool {
    private final ToolArtifactCollector artifacts;
    private final FashionSearchContextStore contexts;
    private final FashionSearchFeedbackRecorder feedback;
    private final FashionCoreService fashion;
    private final AiTraceLogger trace;
    private com.example.ykdsummer.ai.memory.ConversationHistoryTools verifiedMemory;
    @Autowired(required=false)
    void setVerifiedMemory(com.example.ykdsummer.ai.memory.ConversationHistoryTools memory){this.verifiedMemory=memory;}

    @Autowired
    public FashionFeedbackTools(
            ToolArtifactCollector artifacts,
            FashionSearchContextStore contexts,
            FashionSearchFeedbackRecorder feedback,
            ObjectProvider<FashionCoreService> fashion,
            AiTraceLogger trace
    ) {
        this(artifacts, contexts, feedback, fashion.getIfAvailable(), trace);
    }

    public FashionFeedbackTools(
            ToolArtifactCollector artifacts,
            FashionSearchContextStore contexts,
            FashionSearchFeedbackRecorder feedback,
            FashionCoreService fashion,
            AiTraceLogger trace
    ) {
        this.artifacts = artifacts;
        this.contexts = contexts;
        this.feedback = feedback;
        this.fashion = fashion;
        this.trace = trace;
    }

    public String recordFashionSearchFeedback(String outcome,String correction,String dimension,String value,String polarity){
        return recordFashionSearchFeedback(outcome,correction,dimension,value,polarity,"");
    }
    @Tool(name = "record_fashion_search_feedback", description = "当用户明确表达本次衣服检索满意、不满意、喜欢、不喜欢，"
            + "或给出‘不是短裤/不要牛仔/换成黑色’等纠正后调用。它只记录当前最近一次检索的反馈，不修改公共图片数据。"
            + "只有用户明确表达长期喜欢或不喜欢时，才同时传 preferenceDimension、preferenceValue、preferencePolarity，"
            + "不要根据一次普通查询擅自写入长期偏好。")
    public String recordFashionSearchFeedback(
            @ToolParam(required = true, description = "反馈结果：SATISFIED、UNSATISFIED 或 REFINED。") String outcome,
            @ToolParam(required = false, description = "用户的纠正或简短原因，例如 不要牛仔、颜色太深；只传必要内容。") String correction,
            @ToolParam(required = false, description = "明确长期偏好的维度，例如 COLOR、STYLE、FIT、MATERIAL、CATEGORY。") String preferenceDimension,
            @ToolParam(required = false, description = "明确长期偏好的规范值，例如 BLACK、DENIM、RELAXED。") String preferenceValue,
            @ToolParam(required = false, description = "长期偏好极性：POSITIVE 或 NEGATIVE。") String preferencePolarity,
            @ToolParam(required = false, description = "用户明确谈及的具体类别，例如JACKET/T_SHIRT；不得把一类偏好扩大为全局") String preferenceCategory
    ) {
        String userId = currentUser();
        if (userId == null) return "当前会话身份不可用，暂时不能记录穿搭反馈。";
        String normalizedOutcome = safe(preferenceOutcome(outcome));
        if (!normalizedOutcome.equals("SATISFIED") && !normalizedOutcome.equals("UNSATISFIED")
                && !normalizedOutcome.equals("REFINED")) {
            return "反馈结果无效：请使用 SATISFIED、UNSATISFIED 或 REFINED。";
        }
        FashionSearchContext context = contexts.last(userId).orElse(null);
        if (context == null) return "当前没有可关联的最近一次服装检索，暂不记录反馈。";
        FashionSearchFeedbackEvent event = new FashionSearchFeedbackEvent(
                java.time.Instant.now(), normalizedOutcome, safe(correction), context);
        feedback.record(userId, event);
        trace.toolCall("record_fashion_search_feedback", "outcome=" + normalizedOutcome
                + ", scope=" + context.scope());
        String preferenceResult = saveExplicitPreference(userId, preferenceDimension, preferenceValue,
                preferencePolarity, preferenceCategory);
        trace.toolResult("record_fashion_search_feedback", normalizedOutcome);
        return !preferenceResult.startsWith("SAVED:")
                ? "已记录本次穿搭检索反馈，后续评测会关联这次查询条件。"
                : "已记录本次反馈，并保存你的明确长期偏好。";
    }

    private String saveExplicitPreference(String userId, String dimension, String value, String polarity, String evidence) {
        if (verifiedMemory == null || safe(dimension).isBlank() || safe(value).isBlank() || safe(polarity).isBlank()) return "";
        String normalizedPolarity = safe(polarity).toUpperCase(Locale.ROOT);
        if (!normalizedPolarity.equals("POSITIVE") && !normalizedPolarity.equals("NEGATIVE")) return "";
        try {
            return verifiedMemory.remember(safe(dimension).toUpperCase(Locale.ROOT),safe(value).toUpperCase(Locale.ROOT),normalizedPolarity,
                com.example.ykdsummer.fashion.domain.FashionPreferenceScope.category(evidence));
        } catch (RuntimeException failure) {
            trace.toolFailure("record_fashion_search_feedback", failure);
            return "";
        }
    }

    private String currentUser() {
        String userId = artifacts.userId();
        return userId == null || userId.isBlank() || "unknown".equalsIgnoreCase(userId) ? null : userId;
    }

    private static String preferenceOutcome(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip().toUpperCase(Locale.ROOT);
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }
}
