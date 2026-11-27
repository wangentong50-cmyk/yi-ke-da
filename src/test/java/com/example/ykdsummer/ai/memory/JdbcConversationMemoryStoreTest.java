package com.example.ykdsummer.ai.memory;

import com.example.ykdsummer.persistence.JdbcConversationHistoryStore;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Verifies persistence boundary contracts without touching a developer or production database. */
class JdbcConversationMemoryStoreTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final TransactionTemplate transactions = mock(TransactionTemplate.class);
    private final JdbcConversationHistoryStore conversations = mock(JdbcConversationHistoryStore.class);
    private final Instant now = Instant.parse("2026-09-18T00:00:00Z");
    private final Timestamp cutoff = Timestamp.from(now.minus(Duration.ofDays(90)));
    private final JdbcConversationMemoryStore store = new JdbcConversationMemoryStore(jdbc, transactions, conversations,
            new ConversationMemoryProperties(), Clock.fixed(now, ZoneOffset.UTC));

    @BeforeEach
    @SuppressWarnings("unchecked")
    void transactionsExecuteCallbacks() {
        when(transactions.execute(any())).thenAnswer(invocation ->
                ((TransactionCallback<Object>) invocation.getArgument(0)).doInTransaction(mock(TransactionStatus.class)));
        doAnswer(invocation -> {
            ((java.util.function.Consumer<TransactionStatus>) invocation.getArgument(0)).accept(mock(TransactionStatus.class));
            return null;
        }).when(transactions).executeWithoutResult(any());
    }

    @Test void readbackAlwaysChecksOwnerEpochAndNinetyDayCutoff() {
        assertTrue(store.read("bob", "123").isEmpty());
        verify(jdbc).query(argThat(sql -> sql.contains("c.external_user_id = ?")
                        && sql.contains("m.created_at >= ?") && sql.contains("m.memory_epoch = c.memory_epoch")),
                org.mockito.ArgumentMatchers.<RowMapper<ConversationMemoryStore.Message>>any(), eq("bob"), eq(123L), eq(cutoff));
    }

    @Test void forgedEvidenceIdentifiersDoNotReachSql() {
        assertTrue(store.read("bob", "1 OR 1=1").isEmpty());
        verifyNoInteractions(jdbc);
    }

    @Test void explicitSoftNegativeIsStoredAsDurableRankingPolicyAndResetsOldVisualState() {
        var turn=new ConversationMemoryStore.Turn(1,3,42,"turn-a");
        String original="以后少推荐蓝色POLO";
        when(jdbc.queryForObject(contains("SELECT memory_epoch"),eq(Long.class),eq(1L),eq("alice"))).thenReturn(3L);
        when(jdbc.query(contains("SELECT content FROM chat_messages"),
            org.mockito.ArgumentMatchers.<RowMapper<String>>any(),eq(42L),eq(1L),eq(3L),eq(cutoff)))
            .thenReturn(java.util.List.of(original));
        when(jdbc.queryForObject(contains("SELECT id FROM app_users"),eq(Long.class),eq("alice"))).thenReturn(7L);
        try(var grant=PreferenceWriteAuthorization.open("alice",original,"COLOR","BLUE","NEGATIVE","POLO")) {
            store.rememberPreference("alice",turn,"COLOR","BLUE","NEGATIVE","POLO","SOFT");
        }
        verify(jdbc).update(contains("INSERT INTO fashion_user_preferences"),eq(7L),eq("COLOR"),eq("BLUE"),
            eq("NEGATIVE"),eq("USER_DECLARED_SOFT"),eq(42L),any(Timestamp.class),eq("CATEGORY"),eq("POLO"));
        verify(jdbc).update("DELETE FROM fashion_visual_memory_state WHERE scoped_user_id=? AND preference_key=?",
            "alice","CATEGORY:POLO:COLOR:BLUE");
    }

    @Test void laterExplicitExclusionReplacesTheSoftSource() {
        var turn=new ConversationMemoryStore.Turn(1,3,43,"turn-b");
        String original="以后不要蓝色POLO";
        when(jdbc.queryForObject(contains("SELECT memory_epoch"),eq(Long.class),eq(1L),eq("alice"))).thenReturn(3L);
        when(jdbc.query(contains("SELECT content FROM chat_messages"),
            org.mockito.ArgumentMatchers.<RowMapper<String>>any(),eq(43L),eq(1L),eq(3L),eq(cutoff)))
            .thenReturn(java.util.List.of(original));
        when(jdbc.queryForObject(contains("SELECT id FROM app_users"),eq(Long.class),eq("alice"))).thenReturn(7L);
        try(var grant=PreferenceWriteAuthorization.open("alice",original,"COLOR","BLUE","NEGATIVE","POLO")) {
            store.rememberPreference("alice",turn,"COLOR","BLUE","NEGATIVE","POLO","EXCLUDE");
        }
        verify(jdbc).update(contains("INSERT INTO fashion_user_preferences"),eq(7L),eq("COLOR"),eq("BLUE"),
            eq("NEGATIVE"),eq("USER_DECLARED"),eq(43L),any(Timestamp.class),eq("CATEGORY"),eq("POLO"));
        verify(jdbc).update("DELETE FROM fashion_visual_memory_state WHERE scoped_user_id=? AND preference_key=?",
            "alice","CATEGORY:POLO:COLOR:BLUE");
    }

    @Test void clearFencesLateWritesAndKeepsLongTermPreferencesByDefault() {
        when(conversations.ensureConversation("alice")).thenReturn(1L);
        when(jdbc.queryForObject(anyString(), eq(Long.class), eq(1L), eq("alice"))).thenReturn(3L);
        store.clear("alice", false);
        verify(jdbc).update(contains("memory_epoch = memory_epoch + 1"), eq(Timestamp.from(now)), eq(1L));
        verify(jdbc).update("DELETE FROM chat_messages WHERE conversation_id = ?", 1L);
        verify(jdbc, never()).update(contains("DELETE p FROM fashion_user_preferences"), any(Object[].class));
        assertFalse(store.finish("alice", new ConversationMemoryStore.Turn(1, 2, 7, "old"), "迟到的回答", true));
        verify(jdbc, never()).update(contains("INSERT INTO chat_messages"), any(Object[].class));
    }

    @Test void cleanupDoesNotDeleteNormalizedPreferences() {
        store.purgeExpired();
        verify(jdbc).update("DELETE FROM chat_messages WHERE created_at < ? LIMIT 1000", cutoff);
        verify(jdbc).update("DELETE FROM chat_context_summaries WHERE oldest_source_at < ?", cutoff);
        verify(jdbc, never()).update(contains("DELETE p FROM fashion_user_preferences"), any(Object[].class));
    }

    @Test void databaseReadFailureIsNotReportedAsNoEvidence() {
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<ConversationMemoryStore.Message>>any(),
                eq("bob"), eq(123L), eq(cutoff))).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("unavailable"));
        assertThrows(org.springframework.dao.DataAccessResourceFailureException.class, () -> store.read("bob", "123"));
    }
}
