package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.model.ConversationMessage;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Recovers only the immediately relevant, unfinished visual-edit exchange when
 * a user sends a new image with a short deictic follow-up. It deliberately
 * does not turn arbitrary old image conversations into current instructions.
 */
public final class PendingVisualEditContext {
    private static final Set<String> SHORT_REFERENCES = Set.of(
            "这个", "这个吧", "就这个", "这件", "这件吧", "就这件",
            "这张", "这张吧", "就这张", "它", "用它", "就它",
            "上面这个", "刚才这个", "刚发的这个");
    private static final Set<String> GARMENT_REFERENCES = Set.of(
            "长袖", "短袖", "上衣", "裤子", "外套", "衬衫", "polo", "裙子", "衣服", "这件衣服");
    private static final Set<String> EDIT_ACTIONS = Set.of(
            "换装", "换衣", "换上", "换到", "替换", "试穿", "试衣", "穿到", "套到", "改衣服");
    private static final Set<String> CLARIFICATION_CUES = Set.of(
            "哪件", "哪一件", "哪个", "哪张", "哪一张", "请发", "发一下", "发来",
            "告诉我", "具体想换", "要换什么", "要换哪", "衣服图片", "衣物图片",
            "上衣图片", "裤子图片", "衣服图", "上衣图", "麻烦你说", "说一下是哪个",
            "描述一下", "具体款式", "颜色和款式", "不确定具体指", "无法确定具体指");
    private static final Set<String> UPLOAD_CUES = Set.of(
            "请发", "发一下", "发来", "发给我", "上传", "把图片发", "发图片");
    private static final Set<String> CLARIFICATION_ANSWERS = Set.of(
            "嗯", "嗯嗯", "是", "是的", "对", "对的", "好", "好的", "可以");
    private static final int HISTORY_WINDOW = 12;

    private PendingVisualEditContext() { }

    public record Continuation(List<ConversationMessage> history, String modelContext) {
        public Continuation {
            history = history == null ? List.of() : List.copyOf(history);
            modelContext = modelContext == null ? "" : modelContext;
        }
    }

    public static boolean isShortVisualReference(String prompt) {
        String normalized = normalize(prompt);
        if (SHORT_REFERENCES.contains(normalized)) return true;
        if (containsAny(normalized, "描述", "分析", "识别", "介绍", "是什么", "看一下图片")) return false;
        return normalized.length() <= 24
                && containsAny(normalized, "上面的", "上面那", "刚才的", "前面的", "之前的", "刚发的")
                && containsAny(normalized, GARMENT_REFERENCES);
    }

    public static Continuation find(String currentPrompt, List<ConversationMessage> history, boolean hasImages) {
        if (!hasImages || !isShortVisualReference(currentPrompt) || history == null || history.size() < 2) {
            return new Continuation(List.of(), "");
        }
        int end = history.size() - 1;
        // Persistent memory snapshots can include the currently pending user row.
        // It is not prior context and must not obscure the last assistant turn.
        while (end >= 0 && isCurrentUserRow(history.get(end), currentPrompt)) end--;
        int floor = Math.max(0, end - HISTORY_WINDOW + 1);
        if (end < 0 || history.get(end).role() != ConversationMessage.Role.ASSISTANT
                || !asksForVisualClarification(history.get(end).text())) {
            return new Continuation(List.of(), "");
        }
        int clarificationIndex = end;
        for (int userIndex = clarificationIndex - 1; userIndex >= floor; userIndex--) {
            ConversationMessage user = history.get(userIndex);
            if (user == null || user.role() != ConversationMessage.Role.USER) continue;
            String text = normalize(user.text());
            if (containsAny(text, EDIT_ACTIONS)) {
                List<ConversationMessage> relevant = List.copyOf(
                        history.subList(userIndex, clarificationIndex + 1));
                String clarificationExchange = relevant.stream()
                        .skip(1)
                        .map(message -> (message.role() == ConversationMessage.Role.USER ? "用户澄清：" : "助手追问：")
                                + compact(message.text()))
                        .collect(java.util.stream.Collectors.joining("\n"));
                String context = "\n[内部待续接视觉换装]"
                        + "\n此前用户的未完成请求：" + compact(user.text())
                        + "\n此前澄清过程：\n" + clarificationExchange
                        + "\n本轮用户发送了新图片，并以短指代或衣物特征指明此前讨论的对象；"
                        + "按当前图片与未完成请求继续。结合像素判断图片角色，不按发送顺序猜测；"
                        + "不要重问已经明确的信息。"
                        + "\n[/内部待续接视觉换装]";
                return new Continuation(relevant, context);
            }
            if (!isRelatedClarificationAnswer(text)) return new Continuation(List.of(), "");
        }
        return new Continuation(List.of(), "");
    }

    private static boolean asksForVisualClarification(String value) {
        String normalized = normalize(value);
        boolean asksAboutGarment = containsAny(normalized,
                "上衣", "裤子", "衣服", "衣物", "服装", "单品", "图片", "照片");
        return asksAboutGarment && (containsAny(normalized, UPLOAD_CUES)
                || containsAny(normalized, CLARIFICATION_CUES));
    }

    private static boolean isRelatedClarificationAnswer(String normalized) {
        boolean mentionsGarment = containsAny(normalized, GARMENT_REFERENCES);
        boolean refersBack = containsAny(normalized, "上面的", "上面那", "刚才", "前面的", "之前的",
                "我发的", "发给你的", "你发的", "这个", "这件", "那个", "那件", "嗯", "是的", "对的", "可以", "好的");
        return mentionsGarment && refersBack
                || CLARIFICATION_ANSWERS.contains(normalized)
                || containsAny(normalized, "长袖", "短袖", "上衣", "裤子", "外套", "衬衫", "polo")
                && containsAny(normalized, "嗯", "是的", "对", "就是");
    }

    private static boolean isCurrentUserRow(ConversationMessage message, String currentPrompt) {
        if (message == null || message.role() != ConversationMessage.Role.USER) return false;
        String row = normalize(message.text());
        String current = normalize(currentPrompt);
        return !current.isBlank() && row.startsWith(current);
    }

    private static String compact(String value) {
        if (value == null) return "";
        String text = value.replaceAll("\\s+", " ").strip();
        return text.length() <= 900 ? text : text.substring(0, 900) + "…";
    }

    private static String normalize(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT)
                .replaceAll("[\\s，。！!？?、；;：:'\"“”‘’`\\[\\]（）()]+", "").strip();
    }

    private static boolean containsAny(String value, Set<String> terms) {
        return terms.stream().anyMatch(value::contains);
    }

    private static boolean containsAny(String value, String... terms) {
        for (String term : terms) if (value.contains(term)) return true;
        return false;
    }
}
