package com.example.ykdsummer.ai.memory;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Structural/provenance validation, not a claim that model paraphrases are semantically infallible. */
final class ConversationSummaryCodec {
    private static final ObjectMapper JSON = new ObjectMapper();
    private ConversationSummaryCodec() { }

    static String validate(String raw, String previous, List<ConversationMemoryStore.Message> prefix, int maxCharacters) {
        try {
            if (raw == null || raw.length() > maxCharacters) throw new IllegalArgumentException("Summary too large");
            Set<Long> allowed = new HashSet<>();
            prefix.forEach(m -> allowed.add(m.id()));
            if (previous != null && !previous.isBlank()) {
                for (JsonNode fact : JSON.readTree(previous).path("facts")) {
                    for (JsonNode id : fact.path("sourceMessageIds")) allowed.add(id.asLong());
                }
            }
            JsonNode root = JSON.readTree(raw);
            if (root == null || !root.isObject() || root.size() != 1 || !root.path("facts").isArray()
                    || root.path("facts").size() > 12) throw new IllegalArgumentException("Invalid summary schema");
            for (JsonNode fact : root.path("facts")) {
                if (!fact.isObject() || fact.size() != 2 || !fact.path("text").isTextual()
                        || fact.path("text").asText().isBlank() || fact.path("text").asText().length() > 400
                        || !fact.path("sourceMessageIds").isArray() || fact.path("sourceMessageIds").isEmpty()
                        || fact.path("sourceMessageIds").size() > 10) throw new IllegalArgumentException("Invalid summary fact");
                for (JsonNode id : fact.path("sourceMessageIds")) {
                    if (!id.isIntegralNumber() || !id.canConvertToLong() || !allowed.contains(id.longValue())) {
                        throw new IllegalArgumentException("Unknown summary evidence");
                    }
                }
            }
            return JSON.writeValueAsString(root);
        } catch (java.io.IOException malformed) {
            throw new IllegalArgumentException("Invalid summary JSON", malformed);
        }
    }
}
