package com.example.ykdsummer.ai.memory;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

/** MySQL-backed, lease-based summary queue. */
@Repository
@ConditionalOnProperty(name = {"app.persistence.enabled", "app.ai.memory.enabled"}, havingValue = "true")
public class JdbcConversationSummaryJobStore implements ConversationSummaryJobStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    @Autowired
    public JdbcConversationSummaryJobStore(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    @Override
    public void enqueue(Job job) {
        if (job == null || job.userId() == null || job.userId().isBlank()) {
            throw new IllegalArgumentException("Summary job identity is required");
        }
        transactions.executeWithoutResult(tx -> jdbc.update("""
                INSERT INTO chat_memory_summary_jobs(
                    conversation_id, external_user_id, memory_epoch, user_message_id, memory_turn_key,
                    status, lease_token, lease_until, next_attempt_at, attempts, last_error_code, updated_at)
                VALUES (?, ?, ?, ?, ?, 'PENDING', NULL, NULL, ?, 0, NULL, CURRENT_TIMESTAMP(6))
                ON DUPLICATE KEY UPDATE
                    external_user_id = VALUES(external_user_id),
                    memory_epoch = VALUES(memory_epoch),
                    user_message_id = VALUES(user_message_id),
                    memory_turn_key = VALUES(memory_turn_key),
                    status = CASE WHEN status = 'RUNNING' AND lease_until > CURRENT_TIMESTAMP(6)
                                  THEN 'RUNNING' ELSE 'PENDING' END,
                    lease_token = CASE WHEN status = 'RUNNING' AND lease_until > CURRENT_TIMESTAMP(6)
                                       THEN lease_token ELSE NULL END,
                    lease_until = CASE WHEN status = 'RUNNING' AND lease_until > CURRENT_TIMESTAMP(6)
                                       THEN lease_until ELSE NULL END,
                    next_attempt_at = LEAST(next_attempt_at, VALUES(next_attempt_at)),
                    last_error_code = NULL,
                    updated_at = CURRENT_TIMESTAMP(6)
                """, job.conversationId(), job.userId(), job.epoch(), job.userMessageId(), job.turnKey(),
                Timestamp.from(job.nextAttemptAt() == null ? Instant.now() : job.nextAttemptAt())));
    }

    @Override
    public List<Job> claimDue(Instant now, int limit, Duration lease) {
        int boundedLimit = Math.max(1, Math.min(50, limit));
        Instant leaseUntil = now.plus(lease == null || lease.isNegative() || lease.isZero()
                ? Duration.ofMinutes(2) : lease);
        return transactions.execute(tx -> {
            List<Job> due = jdbc.query("""
                    SELECT conversation_id, external_user_id, memory_epoch, user_message_id, memory_turn_key,
                        status, lease_token, lease_until, next_attempt_at, attempts, last_error_code
                    FROM chat_memory_summary_jobs
                    WHERE (status = 'PENDING' AND next_attempt_at <= ?)
                       OR (status = 'RUNNING' AND lease_until IS NOT NULL AND lease_until < ?)
                    ORDER BY next_attempt_at, conversation_id
                    LIMIT ? FOR UPDATE SKIP LOCKED
                    """, this::job, Timestamp.from(now), Timestamp.from(now), boundedLimit);
            return due.stream().map(job -> {
                String leaseToken = UUID.randomUUID().toString();
                jdbc.update("""
                        UPDATE chat_memory_summary_jobs
                        SET status = 'RUNNING', lease_token = ?, lease_until = ?, attempts = attempts + 1,
                            last_error_code = NULL, updated_at = CURRENT_TIMESTAMP(6)
                        WHERE conversation_id = ?
                          AND ((status = 'PENDING' AND next_attempt_at <= ?)
                            OR (status = 'RUNNING' AND lease_until IS NOT NULL AND lease_until < ?))
                        """, leaseToken, Timestamp.from(leaseUntil), job.conversationId(),
                        Timestamp.from(now), Timestamp.from(now));
                return new Job(job.conversationId(), job.userId(), job.epoch(), job.userMessageId(), job.turnKey(),
                        "RUNNING", leaseToken, leaseUntil, job.nextAttemptAt(), job.attempts() + 1,
                        job.lastErrorCode());
            }).toList();
        });
    }

    @Override
    public void complete(Job job) {
        if (job == null || job.leaseToken() == null) return;
        jdbc.update("""
                UPDATE chat_memory_summary_jobs
                SET status = 'DONE', lease_token = NULL, lease_until = NULL,
                    last_error_code = NULL, updated_at = CURRENT_TIMESTAMP(6)
                WHERE conversation_id = ? AND lease_token = ?
                """, job.conversationId(), job.leaseToken());
    }

    @Override
    public void retry(Job job, Instant nextAttemptAt, String errorCode) {
        if (job == null || job.leaseToken() == null) return;
        jdbc.update("""
                UPDATE chat_memory_summary_jobs
                SET status = 'PENDING', lease_token = NULL, lease_until = NULL,
                    next_attempt_at = ?, last_error_code = ?, updated_at = CURRENT_TIMESTAMP(6)
                WHERE conversation_id = ? AND lease_token = ?
                """, Timestamp.from(nextAttemptAt == null ? Instant.now().plusSeconds(60) : nextAttemptAt),
                boundedError(errorCode), job.conversationId(), job.leaseToken());
    }

    private Job job(ResultSet rs, int row) throws SQLException {
        Timestamp leaseUntil = rs.getTimestamp("lease_until");
        Timestamp nextAttempt = rs.getTimestamp("next_attempt_at");
        return new Job(rs.getLong("conversation_id"), rs.getString("external_user_id"),
                rs.getLong("memory_epoch"), rs.getLong("user_message_id"), rs.getString("memory_turn_key"),
                rs.getString("status"), rs.getString("lease_token"),
                leaseUntil == null ? null : leaseUntil.toInstant(),
                nextAttempt == null ? Instant.EPOCH : nextAttempt.toInstant(), rs.getInt("attempts"),
                rs.getString("last_error_code"));
    }

    private static String boundedError(String errorCode) {
        if (errorCode == null || errorCode.isBlank()) return "UNKNOWN";
        return errorCode.length() <= 64 ? errorCode : errorCode.substring(0, 64);
    }
}
