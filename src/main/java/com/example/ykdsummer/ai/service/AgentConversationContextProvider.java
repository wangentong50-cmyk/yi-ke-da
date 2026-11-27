package com.example.ykdsummer.ai.service;

/** Channel-owned, user-scoped facts shared with both the planner and the conversation model. */
public interface AgentConversationContextProvider {
    String contextFor(String userId);
}
