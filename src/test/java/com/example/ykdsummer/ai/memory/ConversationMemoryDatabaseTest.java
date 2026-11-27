package com.example.ykdsummer.ai.memory;

import com.example.ykdsummer.persistence.JdbcConversationHistoryStore;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real local SQL/transaction tests in a throwaway H2 schema; not a substitute for a MySQL migration test. */
class ConversationMemoryDatabaseTest {
    private static final Instant NOW = Instant.parse("2026-09-18T00:00:00Z");
    private JdbcTemplate jdbc;
    private JdbcConversationMemoryStore store;
    @BeforeEach void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:conversation_" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("CREATE TABLE chat_conversations(id BIGINT PRIMARY KEY, external_user_id VARCHAR(255), memory_epoch BIGINT DEFAULT 0, summary_revision BIGINT DEFAULT 0, memory_cleared_at TIMESTAMP(6))");
        jdbc.execute("CREATE TABLE app_users(id BIGINT PRIMARY KEY, external_user_id VARCHAR(255))");
        jdbc.execute("""
                CREATE TABLE chat_messages(id BIGINT AUTO_INCREMENT PRIMARY KEY, conversation_id BIGINT, role VARCHAR(16),
                    content TEXT, direction VARCHAR(16), message_kind VARCHAR(16), memory_epoch BIGINT DEFAULT 0,
                    memory_turn_key VARCHAR(64), memory_status VARCHAR(16) DEFAULT 'COMPLETE', created_at TIMESTAMP(6),
                    UNIQUE(conversation_id,memory_epoch,memory_turn_key,role))
                """);
        jdbc.execute("""
                CREATE TABLE chat_context_summaries(conversation_id BIGINT PRIMARY KEY, memory_epoch BIGINT, revision BIGINT,
                    covered_message_id BIGINT, oldest_source_at TIMESTAMP(6), summary_json TEXT)
                """);
        jdbc.execute("""
                CREATE TABLE chat_memory_vector_jobs(
                    source_message_id BIGINT PRIMARY KEY, conversation_id BIGINT, memory_epoch BIGINT,
                    vector_id VARCHAR(64), status VARCHAR(24), next_attempt_at TIMESTAMP(6), updated_at TIMESTAMP(6))
                """);
        jdbc.execute("""
                CREATE TABLE fashion_user_preferences(app_user_id BIGINT, dimension_code VARCHAR(32), value_code VARCHAR(128),
                    polarity VARCHAR(16), weight DECIMAL, confidence DECIMAL, source VARCHAR(32), last_evidence VARCHAR(512),
                    source_message_id BIGINT, source_expires_at TIMESTAMP(6), updated_at TIMESTAMP(6) DEFAULT CURRENT_TIMESTAMP,
                    scope_type VARCHAR(32) DEFAULT 'EXPLICIT_GLOBAL',scope_code VARCHAR(64) DEFAULT '',
                    UNIQUE(app_user_id,scope_type,scope_code,dimension_code,value_code,polarity))
                """);
        jdbc.execute("CREATE TABLE fashion_visual_memory_state(scoped_user_id VARCHAR(190), preference_key VARCHAR(240), status VARCHAR(24), exceptions_json TEXT, PRIMARY KEY(scoped_user_id,preference_key))");
        jdbc.update("INSERT INTO app_users VALUES (1, 'alice'), (2, 'bob')");
        jdbc.update("INSERT INTO chat_conversations(id,external_user_id) VALUES (1, 'alice'), (2, 'bob')");
        var legacy = mock(JdbcConversationHistoryStore.class);
        when(legacy.ensureConversation("alice")).thenReturn(1L);
        when(legacy.ensureConversation("bob")).thenReturn(2L);
        store = new JdbcConversationMemoryStore(jdbc, new TransactionTemplate(new DataSourceTransactionManager(ds)),
                legacy, new ConversationMemoryProperties(), Clock.fixed(NOW, ZoneOffset.UTC));
    }
    @AfterEach void close() { if (jdbc != null) jdbc.execute("SHUTDOWN"); }
    private void raw(long id, long conversation, int daysAgo, String text) {
        jdbc.update("INSERT INTO chat_messages(id,conversation_id,role,content,memory_turn_key,created_at) VALUES (?,?,'USER',?,?,?)",
                id, conversation, text, "fixture_" + id, Timestamp.from(NOW.minus(Duration.ofDays(daysAgo))));
    }

    @Test void ninetyDayAndOwnerFiltersApplyBeforePhysicalCleanup() {
        raw(1, 1, 89, "小猫白T领口太紧");
        raw(2, 1, 91, "过期的小猫白T");
        raw(3, 2, 1, "别人的小猫白T");
        assertTrue(store.read("alice", "1").isPresent());
        assertTrue(store.read("alice", "2").isEmpty());
        assertTrue(store.read("alice", "3").isEmpty());
        assertEquals(1, store.search("alice", "小猫白T", 5).size());
    }

    @Test void typedHistoryQueryUsesAnExactTimeAndTurnBoundary() {
        raw(1, 1, 2, "同一件衣服的第一次讨论");
        raw(2, 1, 1, "同一件衣服的第二次讨论");

        var query = new ConversationMemoryQuery(
                "", NOW.minus(Duration.ofDays(1)), NOW, "fixture_2", 5);

        var result = store.search("alice", query);

        assertEquals(List.of("2"), result.stream()
                .map(ConversationMemoryStore.Evidence::evidenceId).toList());
    }

    @Test void rawExpiryKeepsNormalizedLongTermPreferenceButRemovesRawEvidence() {
        raw(1, 1, 91, "以后不要推荐红色");
        jdbc.update("""
                INSERT INTO fashion_user_preferences(app_user_id,dimension_code,value_code,polarity,last_evidence,source_message_id,source_expires_at)
                VALUES (1,'COLOR','RED','NEGATIVE','以后不要推荐红色',1,?)
                """, Timestamp.from(NOW.minusSeconds(86400)));
        assertEquals(1, store.purgeExpired());
        assertEquals("EXPLICIT_GLOBAL/ COLOR:RED:NEGATIVE:EXCLUDE", store.preferences("alice"));
        assertEquals("", jdbc.queryForObject("SELECT last_evidence FROM fashion_user_preferences", String.class));
        assertNull(jdbc.queryForObject("SELECT source_message_id FROM fashion_user_preferences", Long.class));
    }

    @Test void softPreferencePersistsAcrossTurnsAndLaterHardRequestReplacesIt() {
        var softTurn=store.begin("alice","soft_turn","以后少推荐蓝色POLO");
        try(var grant=PreferenceWriteAuthorization.open("alice","以后少推荐蓝色POLO","COLOR","BLUE","NEGATIVE","POLO")) {
            store.rememberPreference("alice",softTurn,"COLOR","BLUE","NEGATIVE","POLO","SOFT");
        }
        assertEquals("USER_DECLARED_SOFT",jdbc.queryForObject("SELECT source FROM fashion_user_preferences",String.class));
        assertEquals("CATEGORY/POLO COLOR:BLUE:NEGATIVE:SOFT",store.preferences("alice"));
        assertEquals("",store.preferences("bob"));
        store.finish("alice",softTurn,"已保存",true);
        store.clear("alice",false);
        assertEquals("CATEGORY/POLO COLOR:BLUE:NEGATIVE:SOFT",store.preferences("alice"));

        jdbc.update("INSERT INTO fashion_visual_memory_state VALUES ('alice','CATEGORY:POLO:COLOR:BLUE','SOFT','[]')");
        var hardTurn=store.begin("alice","hard_turn","以后不要蓝色POLO");
        try(var grant=PreferenceWriteAuthorization.open("alice","以后不要蓝色POLO","COLOR","BLUE","NEGATIVE","POLO")) {
            store.rememberPreference("alice",hardTurn,"COLOR","BLUE","NEGATIVE","POLO","EXCLUDE");
        }
        assertEquals("USER_DECLARED",jdbc.queryForObject("SELECT source FROM fashion_user_preferences",String.class));
        assertEquals("CATEGORY/POLO COLOR:BLUE:NEGATIVE:EXCLUDE",store.preferences("alice"));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM fashion_visual_memory_state",Integer.class));
    }

    @Test void duplicateEventReplaysAndClearPreventsLateReplyResurrection() {
        var first = store.begin("alice", "same_event", "继续");
        assertNotNull(store.begin("alice", "same_event", "继续").replayReply());
        assertTrue(store.finish("alice", first, "真实结果", true));
        assertEquals("真实结果", store.begin("alice", "same_event", "继续").replayReply());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM chat_messages", Integer.class));
        var pending = store.begin("alice", "another", "修改");
        store.clear("alice", false);
        assertFalse(store.finish("alice", pending, "迟到的回复", true));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM chat_messages", Integer.class));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"TOP","BOTTOM","OUTERWEAR","ONE_PIECE"})
    void parentPreferenceWritesReadBackAndSurviveANewConversation(String category) {
        String text="以后不要这个类别的黑色衣服";
        var turn=store.begin("alice","parent_scope",text);
        try(var grant=PreferenceWriteAuthorization.open("alice",text,"COLOR","BLACK","NEGATIVE",category)) {
            store.rememberPreference("alice",turn,"COLOR","BLACK","NEGATIVE",category,"EXCLUDE");
            store.rememberPreference("alice",turn,"COLOR","BLACK","NEGATIVE",category,"EXCLUDE");
        }
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM fashion_user_preferences",Integer.class));
        assertEquals("CATEGORY/"+category+" COLOR:BLACK:NEGATIVE:EXCLUDE",store.preferences("alice"));
        assertEquals("",store.preferences("bob"));
        store.finish("alice",turn,"已保存",true);
        store.clear("alice",false);
        assertEquals("CATEGORY/"+category+" COLOR:BLACK:NEGATIVE:EXCLUDE",store.preferences("alice"));
        assertEquals("",store.preferences("bob"));
    }

    @Test void authorizationCannotBeReusedForAnotherUserScopeOrCurrentSource() {
        var turn=store.begin("alice","source_check","以后不要黑色上衣");
        try(var grant=PreferenceWriteAuthorization.open("alice","以后不要黑色上衣","COLOR","BLACK","NEGATIVE","TOP")) {
            var rejected=assertThrows(PreferenceWriteRejectedException.class,()->
                store.rememberPreference("alice",turn,"COLOR","BLACK","NEGATIVE","BOTTOM","EXCLUDE"));
            assertEquals(PreferenceWriteRejectedException.Reason.SOURCE_NOT_VERIFIED,rejected.reason());
        }
        try(var grant=PreferenceWriteAuthorization.open("bob","以后不要黑色上衣","COLOR","BLACK","NEGATIVE","TOP")) {
            assertThrows(PreferenceWriteRejectedException.class,()->
                store.rememberPreference("alice",turn,"COLOR","BLACK","NEGATIVE","TOP","EXCLUDE"));
        }
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM fashion_user_preferences",Integer.class));
    }

    @Test void clearedTurnReturnsAStaleCodeAndCannotWriteAParentPreference() {
        var turn=store.begin("alice","stale_parent","以后不要黑色上衣");
        store.clear("alice",false);
        try(var grant=PreferenceWriteAuthorization.open("alice","以后不要黑色上衣","COLOR","BLACK","NEGATIVE","TOP")) {
            var rejected=assertThrows(PreferenceWriteRejectedException.class,()->
                store.rememberPreference("alice",turn,"COLOR","BLACK","NEGATIVE","TOP","EXCLUDE"));
            assertEquals(PreferenceWriteRejectedException.Reason.TURN_CHANGED,rejected.reason());
        }
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM fashion_user_preferences",Integer.class));
    }

    @Test void clearFencesStaleVectorRecallBeforeRawRowsDisappear() {
        raw(1, 1, 1, "白色T恤");
        jdbc.update("INSERT INTO chat_memory_vector_jobs VALUES (1,1,0,'vector-1','INDEXED',?,?)",
                Timestamp.from(NOW), Timestamp.from(NOW));

        store.clear("alice", false);

        assertEquals("DELETE_PENDING", jdbc.queryForObject(
                "SELECT status FROM chat_memory_vector_jobs WHERE source_message_id = 1", String.class));
    }

    @Test void summaryExpiryAndUncoveredTailHaveNoSilentGaps() {
        for (int i = 1; i <= 34; i++) raw(i, 1, 1, "消息" + i);
        jdbc.update("INSERT INTO chat_context_summaries VALUES (1,0,0,20,?,?)",
                Timestamp.from(NOW.minusSeconds(86400)), "{\"facts\":[]}");
        var current = store.begin("alice", "current", "继续");
        var snapshot = store.snapshot("alice", current, 100);
        assertEquals(14, snapshot.messages().size());
        assertEquals(21, snapshot.messages().getFirst().id());
        jdbc.update("UPDATE chat_context_summaries SET oldest_source_at = ?", Timestamp.from(NOW.minus(Duration.ofDays(91))));
        assertNull(store.snapshot("alice", current, 100).summary());
        assertEquals(34, store.snapshot("alice", current, 100).messages().size());
    }

    @Test void expiredSummaryReturnsBoundedTailWithExplicitCoverageGap() {
        for (int i = 1; i <= 220; i++) raw(i, 1, 1, "长历史消息" + i);
        jdbc.update("INSERT INTO chat_context_summaries VALUES (1,0,0,20,?,?)",
                Timestamp.from(NOW.minus(Duration.ofDays(91))), "{\"facts\":[]}");

        var current = store.begin("alice", "bounded", "继续");
        var snapshot = store.snapshot("alice", current, 100);

        assertTrue(snapshot.historyIncomplete());
        assertEquals(100, snapshot.messages().size());
        assertEquals("长历史消息121", snapshot.messages().getFirst().text());
        assertEquals("长历史消息220", snapshot.messages().getLast().text());
    }

    @Test void compactionBatchReadsFromTheSummaryCursorAndLeavesRecentMessages() {
        for (int i = 1; i <= 220; i++) raw(i, 1, 1, "可压缩历史" + i);
        var current = store.begin("alice", "rebuild", "继续");

        var batch = store.compactionBatch("alice", current, 0, 200, 10);

        assertEquals(200, batch.size());
        assertEquals(1, batch.getFirst().id());
        assertEquals(200, batch.getLast().id());
        var snapshot = store.snapshot("alice", current, 100);
        assertTrue(store.saveSummary("alice", snapshot,
                new ConversationMemoryStore.Summary(20, "{\"facts\":[]}", NOW.minusSeconds(86400))));
    }

    @Test void staleSummaryCannotOverwriteAnUpdatedEpoch() {
        raw(1, 1, 1, "不要红色");
        var current = store.begin("alice", "current", "继续");
        var snapshot = store.snapshot("alice", current, 100);
        store.clear("alice", false);
        assertFalse(store.saveSummary("alice", snapshot, new ConversationMemoryStore.Summary(1, "{\"facts\":[]}", NOW.minusSeconds(86400))));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM chat_context_summaries", Integer.class));
    }
}
