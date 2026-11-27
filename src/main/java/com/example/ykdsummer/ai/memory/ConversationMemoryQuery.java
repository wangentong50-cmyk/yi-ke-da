package com.example.ykdsummer.ai.memory;

import java.time.Instant;

/** Typed, bounded history lookup for recovery and backend paths. */
public record ConversationMemoryQuery(
        String text,
        Instant from,
        Instant toExclusive,
        String turnKey,
        int limit
) {
    public ConversationMemoryQuery {
        text = text == null ? "" : text.replace('\u0000', ' ').strip();
        if (text.length() > 200) throw new IllegalArgumentException("History query is too long");
        if (from != null && toExclusive != null && !from.isBefore(toExclusive)) {
            throw new IllegalArgumentException("History query time range is invalid");
        }
        turnKey = turnKey == null ? "" : turnKey.strip();
        if (turnKey.length() > 64 || (!turnKey.isEmpty() && !turnKey.matches("[A-Za-z0-9_.:-]+"))) {
            throw new IllegalArgumentException("Invalid history turn key");
        }
        limit = Math.max(1, Math.min(20, limit));
    }

    public static ConversationMemoryQuery text(String text, int limit) {
        return new ConversationMemoryQuery(text, null, null, "", limit);
    }
}
