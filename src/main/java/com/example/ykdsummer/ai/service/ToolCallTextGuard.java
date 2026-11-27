package com.example.ykdsummer.ai.service;

import java.util.Locale;

/**
 * Prevents a model's textual serialization of a tool call from being treated as a user-facing answer.
 * Real tool calls are executed through structured callbacks; these markup fragments are never a result.
 */
public final class ToolCallTextGuard {
    public static final String INVALID_TOOL_OUTPUT_REPLY =
            "这次回复格式异常，包含内部调用内容；我不会把它当作任务结果。请重新询问任务状态。";

    private ToolCallTextGuard() {
    }

    public static String sanitize(String text) {
        if (text == null || text.isBlank()) return text;
        String normalized = text.toLowerCase(Locale.ROOT);
        if (normalized.contains("<invoke") || normalized.contains("</invoke")
                || normalized.contains("<parameter") || normalized.contains("</parameter")
                || normalized.contains("<tool_call") || normalized.contains("</tool_call")
                || normalized.contains("<function_call") || normalized.contains("</function_call")) {
            return INVALID_TOOL_OUTPUT_REPLY;
        }
        return text;
    }
}
