package com.example.ykdsummer.ai.memory;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

/** Local SQL coverage for the summary queue state machine. */
class ConversationSummaryJobStoreDatabaseTest {
    private static final Instant NOW = Instant.parse("2026-09-18T00:00:00Z");
    private JdbcTemplate jdbc;
    private JdbcConversationSummaryJobStore store;

    @BeforeEach void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:summary_jobs_" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("""
                CREATE TABLE chat_memory_summary_jobs(
                    conversation_id BIGINT PRIMARY KEY, external_user_id VARCHAR(255) NOT NULL,
                    memory_epoch BIGINT NOT NULL, user_message_id BIGINT NOT NULL,
                    memory_turn_key VARCHAR(64) NOT NULL, status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
                    lease_token CHAR(36), lease_until TIMESTAMP(6), next_attempt_at TIMESTAMP(6) NOT NULL,
                    attempts INT NOT NULL DEFAULT 0, last_error_code VARCHAR(64), updated_at TIMESTAMP(6))
                """);
        store = new JdbcConversationSummaryJobStore(jdbc, new TransactionTemplate(new DataSourceTransactionManager(ds)));
    }

    @AfterEach void close() { if (jdbc != null) jdbc.execute("SHUTDOWN"); }

    private static ConversationSummaryJobStore.Job job() {
        return new ConversationSummaryJobStore.Job(7, "alice", 2, 31, "turn-31",
                "PENDING", null, null, NOW, 0, null);
    }

    @Test void enqueueClaimCompleteAndRetryUseDurableLeaseState() {
        store.enqueue(job());

        var claimed = store.claimDue(NOW, 4, Duration.ofMinutes(2));
        assertEquals(1, claimed.size());
        assertEquals("RUNNING", claimed.getFirst().status());
        assertNotNull(claimed.getFirst().leaseToken());
        assertEquals(1, jdbc.queryForObject("SELECT attempts FROM chat_memory_summary_jobs", Integer.class));

        store.retry(claimed.getFirst(), NOW.plusSeconds(60), "MODEL_TIMEOUT");
        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM chat_memory_summary_jobs", String.class));
        assertEquals("MODEL_TIMEOUT", jdbc.queryForObject("SELECT last_error_code FROM chat_memory_summary_jobs", String.class));

        var reclaimed = store.claimDue(NOW.plusSeconds(120), 4, Duration.ofMinutes(2));
        assertEquals(1, reclaimed.size());
        store.complete(reclaimed.getFirst());
        assertEquals("DONE", jdbc.queryForObject("SELECT status FROM chat_memory_summary_jobs", String.class));
        assertNull(jdbc.queryForObject("SELECT lease_token FROM chat_memory_summary_jobs", String.class));
    }

    @Test void duplicateEnqueueIsConversationScopedAndDoesNotCopyText() {
        store.enqueue(job());
        store.enqueue(new ConversationSummaryJobStore.Job(7, "alice", 2, 32, "turn-32",
                "PENDING", null, null, NOW.plusSeconds(10), 0, null));

        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM chat_memory_summary_jobs", Integer.class));
        assertEquals(32L, jdbc.queryForObject("SELECT user_message_id FROM chat_memory_summary_jobs", Long.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
                + "WHERE TABLE_NAME = 'CHAT_MEMORY_SUMMARY_JOBS' AND COLUMN_NAME IN ('CONTENT', 'RAW_TEXT')", Integer.class));
    }
}
