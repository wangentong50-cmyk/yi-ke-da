package com.example.ykdsummer.ai.memory;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** Lightweight Chinese bigram/word baseline; deliberately not advertised as BM25. */
final class ConversationRecallRanking {
    private ConversationRecallRanking() { }
    static List<String> terms(String query) {
        if (query == null || query.isBlank()) return List.of();
        String text = query.strip().toLowerCase(Locale.ROOT);
        if (text.length() > 200) throw new IllegalArgumentException("History query is too long");
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (String word : text.split("[^\\p{L}\\p{N}_]+")) {
            if (word.isBlank()) continue;
            if (word.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN)) {
                int[] points = word.codePoints().toArray();
                for (int i = 0; i + 1 < points.length; i++) result.add(new String(points, i, 2));
            } else result.add(word);
        }
        return result.stream().limit(16).toList();
    }
    static List<ConversationMemoryStore.Message> rank(List<ConversationMemoryStore.Message> messages, List<String> terms) {
        return messages.stream().sorted(Comparator.<ConversationMemoryStore.Message>comparingLong(
                m -> terms.stream().filter(t -> m.text().toLowerCase(Locale.ROOT).contains(t)).count()).reversed()
                .thenComparing(ConversationMemoryStore.Message::createdAt, Comparator.reverseOrder())).toList();
    }
}
