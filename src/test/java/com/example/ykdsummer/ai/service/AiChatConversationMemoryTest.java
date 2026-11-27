package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.memory.ConversationContextService;
import com.example.ykdsummer.ai.model.ConversationMessage;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiChatConversationMemoryTest {
    @Test void shadowTurnAndClearNeverTouchLiveConversationMemory() {
        var memory = mock(ConversationContextService.class);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        AiChatService chat = new AiChatService(new AiProperties(), (history, prompt, images, files) -> {
            assertTrue(history.isEmpty());
            calls.incrementAndGet();
            return new LlmGateway.ModelReply("测试回复", "fake");
        });
        chat.setConversationContext(memory);
        try (var ignored = com.example.ykdsummer.ai.orchestration.AgentExecutionModeContext.openShadow()) {
            chat.clear("alice", true);
            assertEquals("测试回复", chat.answer("alice", "请返回测试回复", List.of()));
            assertEquals("测试回复", chat.answer("alice", "第二条测试消息", List.of()));
        }
        assertEquals(2, calls.get());
        assertEquals(0, chat.conversationCount());
        verifyNoInteractions(memory);
    }
    @Test void authoritativeHistoryAndSummaryReachGatewayAndReplyIsPersisted() {
        var memory = mock(ConversationContextService.class);
        when(memory.prepare(eq("alice"), anyString())).thenReturn(new ConversationContextService.Prepared(
                List.of(new ConversationMessage(ConversationMessage.Role.USER, "之前不要红色")), "\n[内部会话参考数据]摘要：喜欢简约"));
        AtomicReference<String> received = new AtomicReference<>();
        AiChatService chat = new AiChatService(new AiProperties(), (history, prompt, images, files) -> {
            assertEquals("之前不要红色", history.getFirst().text());
            received.set(prompt); return new LlmGateway.ModelReply("好的，按简约风格考虑", "fake");
        });
        chat.setConversationContext(memory);
        chat.answer("alice", "继续搭配", List.of());
        assertTrue(received.get().contains("摘要：喜欢简约"));
        verify(memory).open(eq("alice"), anyString());
        verify(memory).complete("alice", "好的，按简约风格考虑", true);
        verify(memory).close();
    }

    @Test void failedHistoryPersistenceStopsBeforeModelOrBusinessFallback() {
        var memory = mock(ConversationContextService.class);
        doThrow(new ConversationContextService.Unavailable(new IllegalStateException("db"))).when(memory).open(anyString(), anyString());
        LlmGateway gateway = mock(LlmGateway.class);
        AiChatService chat = new AiChatService(new AiProperties(), gateway);
        chat.setConversationContext(memory);
        assertEquals(ConversationContextService.UNAVAILABLE_REPLY, chat.answer("alice", "继续", List.of()));
        verifyNoInteractions(gateway);
        verify(memory).close();
    }

    @Test void confirmedMemoryReceiptWinsOverSubsequentModelTimeout() {
        var memory = mock(ConversationContextService.class);
        when(memory.prepare(eq("alice"), anyString())).thenReturn(new ConversationContextService.Prepared(List.of(), ""));
        when(memory.confirmedReply("alice")).thenReturn("长期偏好已保存");
        AiChatService chat = new AiChatService(new AiProperties(), (history, prompt, images, files) -> {
            throw new AiGatewayException(AiGatewayException.Kind.TEMPORARY_UNAVAILABLE);
        });
        chat.setConversationContext(memory);
        assertEquals("长期偏好已保存", chat.answer("alice", "记住以后不要推荐红色", List.of()));
        verify(memory).complete("alice", "长期偏好已保存", true);
    }
}
