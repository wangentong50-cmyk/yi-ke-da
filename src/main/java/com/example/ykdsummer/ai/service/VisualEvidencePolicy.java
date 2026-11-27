package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import java.util.List;
import java.util.Locale;

/** Prevents a model from describing an image that was never inspected in the current turn. */
public final class VisualEvidencePolicy {
    public static final String MISSING_CURRENT_IMAGE_REPLY =
            "我这轮没有收到你说的这张图片，不能根据之前的聊天内容猜。请重新发送图片，再告诉我需要识别或提取哪件衣物。";
    public static final String MISSING_INSPECTION_REPLY =
            "我还没有成功读取这张图片的真实画面，暂时不能可靠描述。请重新发送图片后再试。";

    private VisualEvidencePolicy() { }

    public static boolean requiresCurrentAttachment(String prompt) {
        String text = safe(prompt);
        boolean deictic = containsAny(text, "这张图片", "这张照片", "这张图", "这个图", "这个图片",
                "这个照片", "这幅图", "这幅照片", "该图", "该图片", "本图", "当前这张");
        boolean historical = containsAny(text, "上一张", "刚才", "之前", "前面", "历史");
        return deictic && !historical && containsAny(text, "描述", "识别", "看看", "分析", "判断", "是什么", "有什么");
    }

    public static boolean requiresInspection(String userPrompt, String modelPrompt) {
        String user = safe(userPrompt);
        // A status query about a previously submitted image task reads the
        // durable task ledger; it does not ask the model to inspect pixels.
        if (isImageTaskStatusQuestion(user)) return false;
        // A follow-up such as “刚才这张效果图满意了，只把裤子换掉” refers to
        // the previous generated result as workflow state. It is not a request
        // to describe a newly attached image, so do not replace the truthful
        // asynchronous try-on acknowledgement with the missing-inspection text.
        if (isHistoricalVisualRevisionRequest(user)) return false;
        String model = modelPrompt == null ? "" : modelPrompt;
        return model.contains("## 本轮图片资源")
                || containsAny(user, "图里", "图中", "图片中", "照片中", "画面中", "上一张图片", "刚才的图片")
                || requiresCurrentAttachment(user);
    }

    private static boolean isHistoricalVisualRevisionRequest(String user) {
        boolean historical = containsAny(user, "刚才", "刚刚", "上一张", "上一轮", "上一次",
                "之前", "前面", "调整后的", "生成的这套", "生成的搭配");
        boolean revision = containsAny(user, "换装", "换衣", "替换", "换成", "改成", "改为",
                "试穿", "生成效果图", "新的效果图", "直接生成");
        return historical && revision;
    }

    private static boolean isImageTaskStatusQuestion(String user) {
        boolean taskContext = user.contains("图片任务") || user.contains("图片的任务")
                || user.contains("图片生成失败") || (user.contains("图片") && user.contains("任务"));
        boolean status = containsAny(user, "状态", "成功", "失败", "结果", "生成", "查询",
                "真实失败状态", "读取失败状态", "允许重试", "只重试", "重试受影响");
        return (taskContext && status) || containsAny(user, "真实失败状态", "读取失败状态");
    }

    public static boolean hasInspectionEvidence(List<ToolExecutionEvidence> evidence) {
        return evidence != null && evidence.stream().anyMatch(value ->
                value != null && "IMAGE_INSPECTED".equals(value.kind()) && value.count() > 0);
    }

    /** A verified temporary garment reference plus an executed dataset search also grounds a reply. */
    public static boolean hasGroundedGarmentSearch(List<ToolExecutionEvidence> evidence) {
        if(evidence==null)return false;
        if(evidence.stream().anyMatch(value ->
                value != null && value.provesRetrieval()
                        && "search_temporary_garment_candidates".equals(value.toolName())))return true;
        // A fixed original plus a newly retrieved catalog item is grounded by the
        // executed task's own source proofs, even when this turn has no new pixels.
        String tool="search_quoted_companions";
        return evidence.stream().anyMatch(v->v!=null&&v.provesRetrieval()&&v.count()>0&&tool.equals(v.toolName()))
            &&hasVerifiedSource(evidence,tool,"TEMPORARY_IMAGE")&&hasVerifiedSource(evidence,tool,"EXTERNAL_CANDIDATE");
    }

    private static boolean hasVerifiedSource(List<ToolExecutionEvidence> evidence,String tool,String source){
        return evidence.stream().anyMatch(v->v!=null&&"SOURCE_VERIFIED".equals(v.kind())&&tool.equals(v.toolName())&&source.equals(v.state())&&v.count()>0);
    }

    private static boolean containsAny(String value, String... tokens) {
        for (String token : tokens) if (value.contains(token)) return true;
        return false;
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip().toLowerCase(Locale.ROOT);
    }
}
