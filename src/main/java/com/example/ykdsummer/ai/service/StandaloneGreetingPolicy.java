package com.example.ykdsummer.ai.service;

import java.util.Locale;
import java.util.Set;

/**
 * Keeps a standalone greeting from being pulled into an unrelated, stale task by long chat history.
 * This intentionally recognizes only complete greetings; messages with an actual request still go
 * through normal conversational planning.
 */
public final class StandaloneGreetingPolicy {
    private static final Set<String> GREETINGS = Set.of(
            "哈喽", "哈罗", "嗨", "你好", "您好", "早上好", "上午好", "中午好", "下午好",
            "晚上好", "在吗", "hello", "hi", "hey"
    );
    public static final String REPLY = "哈喽！我在，有什么需要我帮你？";

    private StandaloneGreetingPolicy() {
    }

    public static boolean matches(String prompt) {
        if (prompt == null || prompt.isBlank()) return false;
        String normalized = prompt.strip().toLowerCase(Locale.ROOT)
                .replaceAll("[\\s!！。,.，?？~～]+", "");
        return GREETINGS.contains(normalized);
    }
}
