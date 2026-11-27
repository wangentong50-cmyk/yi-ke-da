package com.example.ykdsummer.ai.memory;

import java.util.List;

public interface ConversationSemanticRecall {
    List<String> candidates(String userId, String query, int limit);
}
