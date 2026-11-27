package com.example.ykdsummer.ai.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.service.AiChatService;
import java.util.Optional;
import java.util.List;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class ConversationHistoryToolsTest {

    @Test
    void clearFailureCannotBeRewrittenAsSuccessfulDeletion() {
        ConversationMemoryStore store = mock(ConversationMemoryStore.class);
        ConversationContextService context = new ConversationContextService(
                store, new ConversationMemoryProperties(), (userId, snapshot, prompt) -> Optional.empty());
        AiChatService chat = mock(AiChatService.class);
        ObjectProvider<AiChatService> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(chat);
        doThrow(new IllegalStateException("database unavailable"))
                .when(chat).clear("alice", false);
        when(store.begin(eq("alice"), anyString(), anyString()))
                .thenReturn(new ConversationMemoryStore.Turn(1, 0, 31, "current"));

        ConversationHistoryTools tools = new ConversationHistoryTools(store, context, provider);
        try (AgentSessionContext.Scope ignored = AgentSessionContext.open(
                new AgentSessionContext.Snapshot("alice", "session-1", "清空聊天记忆"))) {
            context.open("alice", "清空聊天记忆");
            String toolReply = tools.clear(false);

            assertThat(toolReply).startsWith("UNAVAILABLE");
            assertThat(context.authoritativeReply("alice", toolReply))
                    .doesNotStartWith("已清空");
            context.close();
        }
    }

    @Test
    void preciseHistoryToolPassesTypedTimeAndTurnFiltersToTheStore() {
        ConversationMemoryStore store = mock(ConversationMemoryStore.class);
        ConversationContextService context = new ConversationContextService(
                store, new ConversationMemoryProperties(), (userId, snapshot, prompt) -> Optional.empty());
        ObjectProvider<AiChatService> provider = mock(ObjectProvider.class);
        ConversationHistoryTools tools = new ConversationHistoryTools(store, context, provider);
        when(store.search(eq("alice"), org.mockito.ArgumentMatchers.any(ConversationMemoryQuery.class)))
                .thenReturn(List.of(new ConversationMemoryStore.Evidence("9", List.of(
                        new ConversationMemoryStore.Message(9, "turn-9",
                                com.example.ykdsummer.ai.model.ConversationMessage.Role.USER,
                                "白色T恤", Instant.now(), "COMPLETE")))));

        try (AgentSessionContext.Scope ignored = AgentSessionContext.open(
                new AgentSessionContext.Snapshot("alice", "session-2", "精确查找"))) {
            String reply = tools.searchPrecise("白色T恤", "2026-09-18T00:00:00Z",
                    "2026-09-19T00:00:00Z", "turn-9");

            assertThat(reply).contains("evidenceId=9", "白色T恤");
            org.mockito.Mockito.verify(store).search(eq("alice"),
                    org.mockito.ArgumentMatchers.argThat(query ->
                            query.turnKey().equals("turn-9")
                                    && query.from().equals(Instant.parse("2026-09-18T00:00:00Z"))));
        }
    }
}
