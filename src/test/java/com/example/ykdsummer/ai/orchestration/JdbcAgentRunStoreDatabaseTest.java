package com.example.ykdsummer.ai.orchestration;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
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

class JdbcAgentRunStoreDatabaseTest {
    private static final Instant NOW = Instant.parse("2026-09-18T00:00:00Z");
    private JdbcTemplate jdbc;
    private JdbcAgentRunStore store;

    @BeforeEach void setup() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:agent_ledger_" + UUID.randomUUID()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("""
                CREATE TABLE agent_runs(
                    run_id VARCHAR(64) PRIMARY KEY, external_user_id VARCHAR(255), intent VARCHAR(64),
                    source_scope VARCHAR(64), goal_summary VARCHAR(800), run_status VARCHAR(32),
                    current_stage VARCHAR(64), remaining_model_requests INT, remaining_tool_rounds INT,
                    deadline_at TIMESTAMP(6), config_version VARCHAR(64),
                    request_id VARCHAR(128), task_version INT DEFAULT 1,
                    pending_action VARCHAR(64) DEFAULT '', target_refs_json TEXT,
                    confirmation_expires_at TIMESTAMP(6),
                    reported_prompt_tokens BIGINT DEFAULT 0, reported_completion_tokens BIGINT DEFAULT 0,
                    reported_total_tokens BIGINT DEFAULT 0, reported_usage_calls INT DEFAULT 0,
                    created_at TIMESTAMP(6), updated_at TIMESTAMP(6))
                """);
        jdbc.execute("""
                CREATE TABLE agent_steps(
                    id BIGINT AUTO_INCREMENT PRIMARY KEY, run_id VARCHAR(64), external_user_id VARCHAR(255),
                    step_id VARCHAR(128), parent_step_id VARCHAR(128), role VARCHAR(32), step_status VARCHAR(32),
                    candidate_refs_json TEXT, evidence_ids_json TEXT, error_code VARCHAR(128),
                    model_requests INT, tool_rounds INT, reported_prompt_tokens BIGINT DEFAULT 0,
                    reported_completion_tokens BIGINT DEFAULT 0, reported_total_tokens BIGINT DEFAULT 0,
                    usage_reported BOOLEAN DEFAULT FALSE, started_at TIMESTAMP(6), completed_at TIMESTAMP(6),
                    created_at TIMESTAMP(6), UNIQUE(run_id, step_id))
                """);
        store = new JdbcAgentRunStore(jdbc, new TransactionTemplate(new DataSourceTransactionManager(ds)),
                new ObjectMapper());
    }

    @AfterEach void close() { if (jdbc != null) jdbc.execute("SHUTDOWN"); }

    @Test void stepAndRunAggregateKeepProviderUsageExplicit() {
        store.start(new AgentRunStore.Run("run-1", "alice", "RECOMMEND", "PERSONAL", "搭配",
                "RUNNING", "PLANNING", 4, 4, NOW.plusSeconds(90), "v1"));
        store.step(new AgentRunStore.Step("run-1", "alice", "planner", "", "MAIN_AGENT", "SUCCESS",
                java.util.List.of(), java.util.List.of(), "", 1, 0, NOW, NOW.plusSeconds(1),
                10, 4, 14, true));
        store.recordUsage("run-1", "alice", 10, 4, 14, true);

        assertEquals(14L, jdbc.queryForObject("SELECT reported_total_tokens FROM agent_runs", Long.class));
        assertEquals(1, jdbc.queryForObject("SELECT reported_usage_calls FROM agent_runs", Integer.class));
        assertTrue(store.findSteps("alice", "run-1").getFirst().usageReported());
        assertEquals(14L, store.findSteps("alice", "run-1").getFirst().totalTokens());
        assertEquals(1, store.find("alice", "run-1").orElseThrow().taskVersion());

        store.updateState("run-1", "alice", "FAILED", "RETRIEVING", "CHECK_RECEIPT",
                java.util.List.of("candidate-1@v2"), NOW.plusSeconds(30));
        AgentRunStore.Run recovered = store.find("alice", "run-1").orElseThrow();
        assertEquals(2, recovered.taskVersion());
        assertEquals("CHECK_RECEIPT", recovered.pendingAction());
        assertEquals(java.util.List.of("candidate-1@v2"), recovered.targetRefs());
        assertEquals(NOW.plusSeconds(30), recovered.confirmationExpiresAt());
    }

    @Test void unknownProviderUsageDoesNotBecomeFabricatedZeroUsageCall() {
        store.start(new AgentRunStore.Run("run-2", "alice", "RECOMMEND", "PERSONAL", "搭配",
                "RUNNING", "PLANNING", 4, 4, NOW.plusSeconds(90), "v1"));
        store.step(new AgentRunStore.Step("run-2", "alice", "planner", "", "MAIN_AGENT", "SUCCESS",
                java.util.List.of(), java.util.List.of(), "", 1, 0, NOW, NOW.plusSeconds(1)));
        store.recordUsage("run-2", "alice", 0, 0, 0, false);

        assertEquals(0L, jdbc.queryForObject("SELECT reported_total_tokens FROM agent_runs", Long.class));
        assertEquals(0, jdbc.queryForObject("SELECT reported_usage_calls FROM agent_runs", Integer.class));
        assertFalse(store.findSteps("alice", "run-2").getFirst().usageReported());
    }
}
