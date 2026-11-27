package com.example.ykdsummer.ai.orchestration;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

/** MySQL-backed Agent lifecycle ledger, enabled only with application persistence. */
@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcAgentRunStore implements AgentRunStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ObjectMapper objectMapper;

    public JdbcAgentRunStore(JdbcTemplate jdbc, TransactionTemplate transactions, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
    }

    @Override
    public void start(Run run) {
        if (run == null) throw new IllegalArgumentException("run is required");
        transactions.executeWithoutResult(tx -> jdbc.update("""
                INSERT INTO agent_runs(
                    run_id, external_user_id, intent, source_scope, goal_summary, run_status,
                    current_stage, remaining_model_requests, remaining_tool_rounds,
                    deadline_at, config_version, request_id, task_version, pending_action,
                    target_refs_json, confirmation_expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE
                    external_user_id = VALUES(external_user_id),
                    request_id = VALUES(request_id),
                    task_version = GREATEST(task_version, VALUES(task_version)),
                    updated_at = CURRENT_TIMESTAMP(6)
                """, run.runId(), run.userId(), run.intent(), run.sourceScope(), run.goalSummary(),
                run.status(), run.stage(), run.remainingModelRequests(), run.remainingToolRounds(),
                Timestamp.from(run.deadline()), run.configVersion(), emptyToNull(run.requestId()),
                run.taskVersion(), emptyToNull(run.pendingAction()), json(run.targetRefs()),
                timestamp(run.confirmationExpiresAt())));
    }

    @Override
    public void step(Step step) {
        if (step == null) throw new IllegalArgumentException("step is required");
        transactions.executeWithoutResult(tx -> jdbc.update("""
                INSERT INTO agent_steps(
                    run_id, external_user_id, step_id, parent_step_id, role, step_status,
                    candidate_refs_json, evidence_ids_json, error_code, model_requests,
                    tool_rounds, reported_prompt_tokens, reported_completion_tokens,
                    reported_total_tokens, usage_reported, started_at, completed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE step_id = VALUES(step_id)
                """, step.runId(), step.userId(), step.stepId(), emptyToNull(step.parentStepId()),
                step.role(), step.status(), json(step.candidateRefs()), json(step.evidenceIds()),
                step.errorCode(), step.modelRequests(), step.toolRounds(), step.promptTokens(),
                step.completionTokens(), step.totalTokens(), step.usageReported(),
                Timestamp.from(step.startedAt()), Timestamp.from(step.completedAt())));
    }

    @Override
    public void update(String runId, String userId, String status, String stage) {
        String safeRunId = required(runId, "runId");
        String safeUserId = required(userId, "userId");
        jdbc.update("""
                UPDATE agent_runs SET run_status = ?, current_stage = ?, pending_action = ?,
                    task_version = task_version + 1, updated_at = CURRENT_TIMESTAMP(6)
                WHERE run_id = ? AND external_user_id = ?
                """, bounded(status, 32), bounded(stage, 64), bounded(stage, 64),
                safeRunId, safeUserId);
    }

    @Override
    public void updateState(String runId, String userId, String status, String stage,
            String pendingAction, List<String> targetRefs, java.time.Instant confirmationExpiresAt) {
        String safeRunId = required(runId, "runId");
        String safeUserId = required(userId, "userId");
        jdbc.update("""
                UPDATE agent_runs SET run_status = ?, current_stage = ?, pending_action = ?,
                    target_refs_json = ?, confirmation_expires_at = ?, task_version = task_version + 1,
                    updated_at = CURRENT_TIMESTAMP(6)
                WHERE run_id = ? AND external_user_id = ?
                """, bounded(status, 32), bounded(stage, 64), bounded(pendingAction, 64),
                json(targetRefs), timestamp(confirmationExpiresAt), safeRunId, safeUserId);
    }

    @Override
    public Optional<Run> find(String userId, String runId) {
        try {
            return Optional.ofNullable(jdbc.queryForObject("""
                    SELECT run_id, external_user_id, intent, source_scope, goal_summary, run_status,
                        current_stage, remaining_model_requests, remaining_tool_rounds,
                        deadline_at, config_version, request_id, task_version, pending_action,
                        target_refs_json, confirmation_expires_at
                    FROM agent_runs WHERE external_user_id = ? AND run_id = ?
                    """, (rs, row) -> new Run(
                            rs.getString("run_id"), rs.getString("external_user_id"),
                            rs.getString("intent"), rs.getString("source_scope"),
                            rs.getString("goal_summary"), rs.getString("run_status"),
                            rs.getString("current_stage"), rs.getInt("remaining_model_requests"),
                            rs.getInt("remaining_tool_rounds"), rs.getTimestamp("deadline_at").toInstant(),
                            rs.getString("config_version"), rs.getString("request_id"),
                            rs.getInt("task_version"), rs.getString("pending_action"),
                            readIds(rs.getString("target_refs_json")), instant(rs, "confirmation_expires_at")),
                    userId, runId));
        } catch (EmptyResultDataAccessException ignored) {
            return Optional.empty();
        }
    }

    @Override
    public boolean claimRecovery(String userId, String runId) {
        int updated = jdbc.update("""
                UPDATE agent_runs
                SET run_status = 'RECOVERING', current_stage = 'RECOVERY_CHECK',
                    pending_action = 'CHECK_RECEIPT', task_version = task_version + 1,
                    updated_at = CURRENT_TIMESTAMP(6)
                WHERE external_user_id = ? AND run_id = ?
                  AND (run_status = 'FAILED'
                       OR (run_status IN ('RUNNING', 'PREPARED') AND deadline_at < CURRENT_TIMESTAMP(6)))
                """, required(userId, "userId"), required(runId, "runId"));
        return updated == 1;
    }

    @Override
    public boolean claimRecovery(String userId, String runId, int expectedTaskVersion) {
        int updated = jdbc.update("""
                UPDATE agent_runs
                SET run_status = 'RECOVERING', current_stage = 'RECOVERY_CHECK',
                    pending_action = 'CHECK_RECEIPT', task_version = task_version + 1,
                    updated_at = CURRENT_TIMESTAMP(6)
                WHERE external_user_id = ? AND run_id = ? AND task_version = ?
                  AND (run_status = 'FAILED'
                       OR (run_status IN ('RUNNING', 'PREPARED') AND deadline_at < CURRENT_TIMESTAMP(6)))
                """, required(userId, "userId"), required(runId, "runId"),
                Math.max(1, expectedTaskVersion));
        return updated == 1;
    }

    @Override
    public void releaseRecovery(String userId, String runId, String status, String stage) {
        jdbc.update("""
                UPDATE agent_runs
                SET run_status = ?, current_stage = ?, pending_action = ?,
                    task_version = task_version + 1, updated_at = CURRENT_TIMESTAMP(6)
                WHERE external_user_id = ? AND run_id = ? AND run_status = 'RECOVERING'
                """, bounded(status, 32), bounded(stage, 64), bounded(stage, 64),
                required(userId, "userId"), required(runId, "runId"));
    }

    @Override
    public boolean releaseRecovery(String userId, String runId, String status, String stage,
            int expectedTaskVersion) {
        int updated = jdbc.update("""
                UPDATE agent_runs
                SET run_status = ?, current_stage = ?, pending_action = ?,
                    task_version = task_version + 1, updated_at = CURRENT_TIMESTAMP(6)
                WHERE external_user_id = ? AND run_id = ? AND run_status = 'RECOVERING'
                    AND task_version = ?
                """, bounded(status, 32), bounded(stage, 64), bounded(stage, 64),
                required(userId, "userId"), required(runId, "runId"),
                Math.max(1, expectedTaskVersion));
        return updated == 1;
    }

    @Override
    public Optional<Run> findLatestUnfinished(String userId) {
        try {
            return Optional.ofNullable(jdbc.queryForObject("""
                    SELECT run_id, external_user_id, intent, source_scope, goal_summary, run_status,
                        current_stage, remaining_model_requests, remaining_tool_rounds,
                        deadline_at, config_version, request_id, task_version, pending_action,
                        target_refs_json, confirmation_expires_at
                    FROM agent_runs
                    WHERE external_user_id = ? AND run_status NOT IN ('COMPLETED', 'CANCELLED')
                    ORDER BY updated_at DESC
                    LIMIT 1
                    """, this::mapRun, required(userId, "userId")));
        } catch (EmptyResultDataAccessException ignored) {
            return Optional.empty();
        }
    }

    @Override
    public List<Step> findSteps(String userId, String runId) {
        return jdbc.query("""
                SELECT run_id, external_user_id, step_id, parent_step_id, role, step_status,
                    candidate_refs_json, evidence_ids_json, error_code, model_requests,
                    tool_rounds, reported_prompt_tokens, reported_completion_tokens,
                    reported_total_tokens, usage_reported, started_at, completed_at
                FROM agent_steps
                WHERE external_user_id = ? AND run_id = ?
                ORDER BY created_at ASC, id ASC
                LIMIT 32
                """, (rs, row) -> mapStep(rs), required(userId, "userId"), required(runId, "runId"));
    }

    @Override
    public void recordUsage(String runId, String userId, long promptTokens, long completionTokens,
            long totalTokens, boolean reported) {
        if (!reported) return;
        long safePrompt = Math.max(0L, promptTokens);
        long safeCompletion = Math.max(0L, completionTokens);
        long safeTotal = Math.max(safePrompt + safeCompletion, Math.max(0L, totalTokens));
        jdbc.update("""
                UPDATE agent_runs
                SET reported_prompt_tokens = reported_prompt_tokens + ?,
                    reported_completion_tokens = reported_completion_tokens + ?,
                    reported_total_tokens = reported_total_tokens + ?,
                    reported_usage_calls = reported_usage_calls + 1,
                    updated_at = CURRENT_TIMESTAMP(6)
                WHERE run_id = ? AND external_user_id = ?
                """, safePrompt, safeCompletion, safeTotal,
                required(runId, "runId"), required(userId, "userId"));
    }

    @Override
    public int reconcileAfterRestart(Instant startupAt) {
        Instant cutoff = startupAt == null ? Instant.now() : startupAt;
        return jdbc.update("""
                UPDATE agent_runs
                SET run_status = 'FAILED', current_stage = 'SERVER_RESTART',
                    pending_action = 'CHECK_RECEIPT', task_version = task_version + 1,
                    updated_at = CURRENT_TIMESTAMP(6)
                WHERE run_status IN ('RUNNING', 'PREPARED', 'RECOVERING')
                  AND updated_at < ?
                """, Timestamp.from(cutoff));
    }

    private Run mapRun(ResultSet rs, int row) throws SQLException {
        return new Run(
                rs.getString("run_id"), rs.getString("external_user_id"),
                rs.getString("intent"), rs.getString("source_scope"),
                rs.getString("goal_summary"), rs.getString("run_status"),
                rs.getString("current_stage"), rs.getInt("remaining_model_requests"),
                rs.getInt("remaining_tool_rounds"), rs.getTimestamp("deadline_at").toInstant(),
                rs.getString("config_version"), rs.getString("request_id"),
                rs.getInt("task_version"), rs.getString("pending_action"),
                readIds(rs.getString("target_refs_json")), instant(rs, "confirmation_expires_at"));
    }

    private Step mapStep(ResultSet rs) throws SQLException {
        return new Step(
                rs.getString("run_id"), rs.getString("external_user_id"),
                rs.getString("step_id"), rs.getString("parent_step_id"),
                rs.getString("role"), rs.getString("step_status"),
                readIds(rs.getString("candidate_refs_json")),
                readIds(rs.getString("evidence_ids_json")),
                rs.getString("error_code"), rs.getInt("model_requests"),
                rs.getInt("tool_rounds"), rs.getTimestamp("started_at").toInstant(),
                rs.getTimestamp("completed_at").toInstant(), rs.getLong("reported_prompt_tokens"),
                rs.getLong("reported_completion_tokens"), rs.getLong("reported_total_tokens"),
                rs.getBoolean("usage_reported"));
    }

    private List<String> readIds(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            return objectMapper.readValue(json,
                    objectMapper.getTypeFactory().constructCollectionType(List.class, String.class));
        } catch (JsonProcessingException ignored) {
            return List.of();
        }
    }

    private String json(List<String> values) {
        try {
            return objectMapper.writeValueAsString(values == null ? List.of() : values);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("Could not serialize Agent step references", failure);
        }
    }

    private static Timestamp timestamp(java.time.Instant value) {
        return value == null ? null : Timestamp.from(value);
    }

    private static java.time.Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String required(String value, String field) {
        String result = value == null ? "" : value.strip();
        if (result.isBlank()) throw new IllegalArgumentException(field + " is required");
        return result;
    }

    private static String bounded(String value, int max) {
        String result = value == null ? "" : value.replace('\u0000', ' ').strip();
        return result.length() <= max ? result : result.substring(0, Math.max(0, max - 1)) + "…";
    }
}
