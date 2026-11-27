package com.example.ykdsummer.ai.memory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Rank fusion uses positions, not incompatible lexical and vector scores; every final hit is re-read. */
@Service
@ConditionalOnProperty(name = {"app.persistence.enabled", "app.ai.memory.enabled"}, havingValue = "true")
public class ConversationRecallService {
    private final ConversationMemoryStore store;
    private final ConversationSemanticRecall semantic;
    @Autowired
    public ConversationRecallService(ConversationMemoryStore store, ObjectProvider<ConversationSemanticRecall> semantic) {
        this(store, semantic.getIfAvailable(() -> (user, query, limit) -> List.of()));
    }
    public ConversationRecallService(ConversationMemoryStore store, ConversationSemanticRecall semantic) {
        this.store = store; this.semantic = semantic;
    }
    public List<ConversationMemoryStore.Evidence> search(String userId, String query, int limit) {
        ConversationRecallRanking.terms(query); // Shared bounded query validation.
        var lexical = store.search(userId, query, 20);
        List<String> vectors;
        try { vectors = semantic.candidates(userId, query, 20); }
        catch (RuntimeException unavailable) { vectors = List.of(); }
        Map<String, Double> ranks = new LinkedHashMap<>();
        fuse(ranks, lexical.stream().map(ConversationMemoryStore.Evidence::evidenceId).toList());
        fuse(ranks, vectors);
        List<ConversationMemoryStore.Evidence> result = new ArrayList<>();
        var seenMessages = new java.util.HashSet<Long>();
        for (String id : ranks.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue(Comparator.reverseOrder()))
                .limit(40).map(Map.Entry::getKey).toList()) {
            var evidence = store.read(userId, id);
            if (evidence.isEmpty() || evidence.get().messages().stream().allMatch(m -> seenMessages.contains(m.id()))) continue;
            result.add(evidence.get());
            evidence.get().messages().forEach(m -> seenMessages.add(m.id()));
            if (result.size() >= Math.max(1, Math.min(5, limit))) break;
        }
        return List.copyOf(result);
    }

    /**
     * Precise, source-of-truth lookup. Filters are applied by the SQL-backed
     * store before ranking/readback; semantic candidates are intentionally not
     * merged here because a vector adapter cannot prove the same time/turn
     * boundary without returning its metadata.
     */
    public List<ConversationMemoryStore.Evidence> search(
            String userId, ConversationMemoryQuery query
    ) {
        if (query == null) return List.of();
        return List.copyOf(store.search(userId, query));
    }
    private static void fuse(Map<String, Double> ranks, List<String> values) {
        var seen = new java.util.HashSet<String>();
        for (int i = 0; i < Math.min(20, values.size()); i++) {
            String id = values.get(i);
            if (id != null && id.matches("[0-9]{1,18}") && seen.add(id)) ranks.merge(id, 1.0 / (61 + i), Double::sum);
        }
    }
}
