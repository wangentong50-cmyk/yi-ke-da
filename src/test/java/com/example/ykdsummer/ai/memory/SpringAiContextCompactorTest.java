package com.example.ykdsummer.ai.memory;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.model.ConversationMessage;
import com.example.ykdsummer.ai.orchestration.AgentExecutionBudget;
import com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder;
import com.example.ykdsummer.ai.service.AiUsageMeter;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SpringAiContextCompactorTest {
    @Test void compactionUsesTheSharedModelCallBudget() {
        ChatModel model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("{\"facts\":[]}")))));
        var compactor = new SpringAiContextCompactor(model, new AiProperties(), new ConversationMemoryProperties(), AiUsageMeter.disabled());
        var rows = List.of(new ConversationMemoryStore.Message(1, "t", ConversationMessage.Role.USER, "不要红色", Instant.now(), "COMPLETE"));
        try (var scope = AgentExecutionBudgetHolder.open(new AgentExecutionBudget(1, 0))) {
            assertTrue(compactor.compact("alice", "", rows).isPresent());
            assertTrue(compactor.compact("alice", "", rows).isEmpty());
        }
        verify(model, times(1)).call(any(Prompt.class));
    }
}
