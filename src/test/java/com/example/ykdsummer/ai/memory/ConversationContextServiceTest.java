package com.example.ykdsummer.ai.memory;

import com.example.ykdsummer.ai.model.ConversationMessage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ConversationContextServiceTest {
    @Test void longHistoryLoadsWholeRecentTurnsWithExplicitCoverageWarning() {
        properties.setMaxContextCharacters(2000);
        var large = messages(1, 30).stream().map(m -> new ConversationMemoryStore.Message(
                m.id(), m.turnKey(), m.role(), "内容".repeat(100), m.createdAt(), m.status())).toList();
        when(store.snapshot(eq("alice"), eq(turn), anyInt()))
                .thenReturn(new ConversationMemoryStore.Snapshot(1, 0, 0, null, large));
        var service = service((u, s, p) -> Optional.empty());
        service.open("alice", "继续");
        var prepared = service.prepare("alice", "继续");
        assertFalse(prepared.history().isEmpty());
        assertTrue(prepared.history().size() < 30);
        assertEquals(ConversationMessage.Role.USER, prepared.history().getFirst().role());
        assertEquals(ConversationMessage.Role.ASSISTANT, prepared.history().getLast().role());
        assertTrue(prepared.context().contains("历史覆盖不完整"));
        assertTrue(prepared.context().contains("原文仍保留"));
        assertTrue(prepared.context().length() + 2 + prepared.history().stream()
                .mapToInt(m -> m.text().length() + 48).sum() <= 2000);
        verify(store, never()).clear(anyString(), anyBoolean());
        verify(store, never()).saveSummary(anyString(), any(), any());
        service.close();
    }
    private static final Instant NOW = Instant.parse("2026-09-18T00:00:00Z");
    private final ConversationMemoryStore store = mock(ConversationMemoryStore.class);
    private final ConversationSummaryJobStore summaryJobs = mock(ConversationSummaryJobStore.class);
    private final ConversationMemoryProperties properties = new ConversationMemoryProperties();
    private final ConversationMemoryStore.Turn turn = new ConversationMemoryStore.Turn(1, 0, 31, "current");

    private ConversationContextService service(ContextCompactor compactor) {
        when(store.begin(eq("alice"), anyString(), anyString())).thenReturn(turn);
        when(store.preferences("alice")).thenReturn("STYLE:SIMPLE:POSITIVE");
        var service = new ConversationContextService(store, properties, compactor);
        service.setSummaryJobs(summaryJobs);
        return service;
    }
    private static List<ConversationMemoryStore.Message> messages(int first, int last) {
        List<ConversationMemoryStore.Message> result = new ArrayList<>();
        for (int id = first; id <= last; id++) result.add(new ConversationMemoryStore.Message(id, "t" + ((id - 1) / 2),
                id % 2 == 1 ? ConversationMessage.Role.USER : ConversationMessage.Role.ASSISTANT,
                "原文" + id, NOW, "COMPLETE"));
        return List.copyOf(result);
    }
    private static ConversationMemoryStore.Snapshot snapshot(ConversationMemoryStore.Summary summary, int from, int to) {
        return new ConversationMemoryStore.Snapshot(1, 0, 0, summary, messages(from, to));
    }

    private static ConversationMemoryStore.Snapshot incompleteSnapshot(
            ConversationMemoryStore.Summary summary, int from, int to) {
        return new ConversationMemoryStore.Snapshot(1, 0, 0, summary, messages(from, to), true);
    }

    @Test void preservesAllUncoveredMessagesNotJustLastTen() {
        var old = new ConversationMemoryStore.Summary(20, "{\"facts\":[]}", NOW);
        when(store.snapshot(eq("alice"), eq(turn), anyInt())).thenReturn(snapshot(old, 21, 34));
        var service = service((u, s, p) -> Optional.empty());
        service.open("alice", "继续");
        var prepared = service.prepare("alice", "继续");
        assertEquals(14, prepared.history().size());
        assertEquals("原文21", prepared.history().getFirst().text());
        assertTrue(prepared.context().contains("STYLE:SIMPLE"));
        service.close();
    }

    @Test void compactionCommitsCursorThenReloadsTail() {
        properties.setSummarizationEnabled(true);
        String json = "{\"facts\":[{\"text\":\"不要红色\",\"sourceMessageIds\":[1]}]}";
        when(store.snapshot(eq("alice"), eq(turn), anyInt())).thenReturn(snapshot(null, 1, 30),
                snapshot(new ConversationMemoryStore.Summary(20, json, NOW), 21, 30));
        when(store.saveSummary(eq("alice"), any(), any())).thenReturn(true);
        var service = service((u, s, p) -> {
            assertEquals(20, p.size());
            assertEquals(20, p.getLast().id());
            return Optional.of(json);
        });
        service.open("alice", "继续");
        var prepared = service.prepare("alice", "继续");
        assertEquals(10, prepared.history().size());
        assertTrue(prepared.context().contains("不要红色"));
        verify(store).saveSummary(eq("alice"), any(), argThat(s -> s.coveredMessageId() == 20));
        service.close();
    }

    @Test void invalidSummaryDoesNotAdvanceCoverage() {
        properties.setSummarizationEnabled(true);
        when(store.snapshot(eq("alice"), eq(turn), anyInt())).thenReturn(snapshot(null, 1, 30));
        var service = service((u, s, p) -> Optional.of("{\"facts\":[{\"text\":\"伪造\",\"sourceMessageIds\":[999]}]}"));
        service.open("alice", "继续");
        assertEquals(30, service.prepare("alice", "继续").history().size());
        verify(store, never()).saveSummary(anyString(), any(), any());
        service.close();
    }

    @Test void rebuildsAnExpiredSummaryFromTheNextDurableBatch() {
        properties.setSummarizationEnabled(true);
        String json = "{\"facts\":[{\"text\":\"不要红色\",\"sourceMessageIds\":[1]}]}";
        when(store.snapshot(eq("alice"), eq(turn), anyInt())).thenReturn(
                incompleteSnapshot(null, 101, 200),
                snapshot(new ConversationMemoryStore.Summary(20, json, NOW), 201, 205));
        when(store.compactionBatch(eq("alice"), eq(turn), eq(0L), anyInt(), anyInt()))
                .thenReturn(messages(1, 20));
        when(store.saveSummary(eq("alice"), any(), any())).thenReturn(true);
        var service = service((u, s, p) -> {
            assertEquals(20, p.size());
            return Optional.of(json);
        });

        service.open("alice", "继续");
        var prepared = service.prepare("alice", "继续");

        assertEquals(5, prepared.history().size());
        verify(store).saveSummary(eq("alice"), any(), argThat(s -> s.coveredMessageId() == 20));
        service.close();
    }

    @Test void concurrentClearDuringCompactionFailsClosed() {
        properties.setSummarizationEnabled(true);
        when(store.snapshot(eq("alice"), eq(turn), anyInt())).thenReturn(snapshot(null, 1, 30))
                .thenThrow(new IllegalStateException("cleared"));
        var service = service((u, s, p) -> Optional.empty());
        service.open("alice", "继续");
        assertThrows(ConversationContextService.Unavailable.class, () -> service.prepare("alice", "继续"));
        service.close();
    }

    @Test void incompleteHistoryCreatesOneDurableRebuildCoordinate() {
        properties.setSummarizationEnabled(true);
        when(store.snapshot(eq("alice"), eq(turn), anyInt())).thenReturn(
                incompleteSnapshot(null, 101, 200), incompleteSnapshot(null, 101, 200));
        var service = service((u, s, p) -> Optional.empty());

        service.open("alice", "继续");
        service.prepare("alice", "继续");

        verify(summaryJobs).enqueue(argThat(job -> job.conversationId() == 1
                && job.epoch() == 0 && job.userMessageId() == 31
                && "current".equals(job.turnKey())));
        service.close();
    }

    @Test void backgroundSummaryJobCompletesAfterOneBoundedBatch() {
        properties.setSummarizationEnabled(true);
        String json = "{\"facts\":[{\"text\":\"不要红色\",\"sourceMessageIds\":[1]}]}";
        var job = new ConversationSummaryJobStore.Job(1, "alice", 0, 31, "current",
                "RUNNING", "lease-1", NOW.plusSeconds(120), NOW, 1, null);
        when(summaryJobs.claimDue(any(), anyInt(), any())).thenReturn(List.of(job));
        when(store.snapshot(eq("alice"), eq(job.turn()), anyInt())).thenReturn(
                incompleteSnapshot(null, 101, 200), snapshot(new ConversationMemoryStore.Summary(20, json, NOW), 201, 205));
        when(store.compactionBatch(eq("alice"), eq(job.turn()), eq(0L), anyInt(), anyInt()))
                .thenReturn(messages(1, 20));
        when(store.saveSummary(eq("alice"), any(), any())).thenReturn(true);
        var service = service((u, s, p) -> Optional.of(json));

        service.maintainSummaryJobs();

        verify(summaryJobs).complete(job);
        verify(summaryJobs, never()).retry(any(), any(), anyString());
    }

    @Test void closeRecordsUnknownAndAlwaysClearsThreadState() {
        var service = service((u, s, p) -> Optional.empty());
        service.open("alice", "继续");
        service.close();
        verify(store).finish(eq("alice"), eq(turn), contains("回执"), eq(false));
        assertThrows(IllegalStateException.class, () -> service.currentTurn("alice"));
    }

    @Test void replyPersistenceFailureDoesNotTurnBusinessSuccessIntoAnotherExecution() {
        var service = service((u, s, p) -> Optional.empty());
        when(store.finish(anyString(), any(), anyString(), anyBoolean())).thenThrow(new IllegalStateException("db down"));
        service.open("alice", "入柜");
        assertDoesNotThrow(() -> service.complete("alice", "业务回执确认完成", true));
        assertDoesNotThrow(service::close);
        assertThrows(IllegalStateException.class, () -> service.currentTurn("alice"));
    }

    @Test void completeTurnBoundaryAndPendingBoundaryArePreserved() {
        assertEquals(18, ConversationContextService.eligiblePrefix(messages(1, 29), 10));
        var rows = new ArrayList<>(messages(1, 30));
        rows.set(4, new ConversationMemoryStore.Message(5, "t2", ConversationMessage.Role.USER, "未完成", NOW, "PENDING"));
        assertEquals(4, ConversationContextService.eligiblePrefix(rows, 10));
    }

    @Test void oversizedHistoryFailsRatherThanDroppingUncoveredMessages() {
        properties.setMaxContextCharacters(2000);
        when(store.snapshot(eq("alice"), eq(turn), anyInt())).thenReturn(snapshot(null, 1, 30));
        var service = service((u, s, p) -> Optional.empty());
        service.open("alice", "继续");
        assertThrows(ConversationContextService.Unavailable.class, () -> service.prepare("alice", "很长".repeat(1000)));
        service.close();
    }

    @Test void unavailableMemoryExposesOnlyAStableOperatorReasonCode() {
        var unavailable = new ConversationContextService.Unavailable(
                new IllegalStateException("Context budget exhausted\nwith private detail"));
        assertEquals("IllegalStateException", unavailable.reasonCode());
        assertEquals("Context budget exhausted with private detail", unavailable.reasonMessage());
        assertFalse(unavailable.reasonMessage().contains("\n"));
    }

    @Test void aModelClaimCannotReplaceAMemoryWriteReceipt() {
        var service = service((u, s, p) -> Optional.empty());
        service.open("alice", "记住以后不要推荐红色");
        service.markPreferenceWriteAttempt("alice");
        assertTrue(service.authoritativeReply("alice", "已经记住了").contains("尚未取得"));
        service.recordReceipt("alice", "已保存明确长期偏好");
        assertEquals("已保存明确长期偏好", service.authoritativeReply("alice", "模型的其他说法"));
        service.close();
    }

    @Test void duplicateDeliveryReplaysWithoutStartingAnotherActiveTurn() {
        var service = service((u, s, p) -> Optional.empty());
        when(store.begin(eq("alice"), anyString(), anyString())).thenReturn(
                new ConversationMemoryStore.Turn(1, 0, 31, "same", "之前的真实回复"));
        var replay = assertThrows(ConversationContextService.Replayed.class, () -> service.open("alice", "原请求"));
        assertEquals("之前的真实回复", replay.reply());
        service.close();
        verify(store, never()).finish(anyString(), any(), anyString(), anyBoolean());
    }

    @Test void authoritativeReceiptIsNotStoredAsASecondTurnAfterClear() {
        var service = service((u, s, p) -> Optional.empty());
        service.open("alice", "清空聊天记忆");
        service.recordReceipt("alice", "已清空聊天记忆");
        assertEquals("已清空聊天记忆", service.authoritativeReply("alice", "模型说已完成"));
        service.clear("alice", false);
        service.close();
        verify(store, never()).finish(anyString(), any(), anyString(), anyBoolean());
    }
}
