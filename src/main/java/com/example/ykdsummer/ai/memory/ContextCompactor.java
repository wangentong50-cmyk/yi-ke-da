package com.example.ykdsummer.ai.memory;

import java.util.List;
import java.util.Optional;

@FunctionalInterface
public interface ContextCompactor {
    Optional<String> compact(String userId, String previousSummary, List<ConversationMemoryStore.Message> prefix);
}
