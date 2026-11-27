package com.example.ykdsummer.persistence;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

/** Durable high-level checkpoint for each iLink inbox workflow. */
@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcILinkOperationStore {
    private static final Duration OPERATION_LEASE = Duration.ofMinutes(10);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public JdbcILinkOperationStore(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    public void start(long inboxId, String workerId, Instant now) {
        String operationId = operationId(inboxId);
        transactions.executeWithoutResult(status -> {
            jdbc.update("""
                    INSERT IGNORE INTO agent_operations(operation_id, inbox_id, operation_type, status)
                    VALUES (?, ?, 'ILINK_REPLY', 'RECEIVED')
                    """, operationId, inboxId);
            int updated = jdbc.update("""
                    UPDATE agent_operations SET status = 'RUNNING', lease_owner = ?, lease_until = ?,
                        failure_code = NULL
                    WHERE operation_id = ? AND status IN ('RECEIVED', 'WAITING_IMAGE', 'READY_TO_SEND', 'RUNNING')
                    """, workerId, Timestamp.from(now.plus(OPERATION_LEASE)), operationId);
            if (updated != 1) {
                throw new IllegalStateException("Durable iLink workflow operation is not claimable");
            }
        });
    }

    public void finish(long inboxId, String workerId, String inboxStatus) {
        String operationStatus = switch (inboxStatus == null ? "UNKNOWN" : inboxStatus) {
            case "ACCEPTED", "FAILED", "WAITING_IMAGE", "READY_TO_SEND", "UNKNOWN" -> inboxStatus;
            default -> "UNKNOWN";
        };
        jdbc.update("""
                UPDATE agent_operations SET status = ?, lease_owner = NULL, lease_until = NULL,
                    failure_code = CASE WHEN ? = 'UNKNOWN' THEN 'OUTCOME_UNKNOWN' ELSE NULL END
                WHERE operation_id = ? AND lease_owner = ? AND status = 'RUNNING'
                """, operationStatus, operationStatus, operationId(inboxId), workerId);
    }

    /** Reconciles crashed workflow checkpoints without repeating potentially non-idempotent tools. */
    public int reconcileExpired(Instant now) {
        Integer updated = jdbc.queryForObject("""
                SELECT COUNT(*) FROM agent_operations
                WHERE status = 'RUNNING' AND lease_until < ?
                """, Integer.class, Timestamp.from(now));
        jdbc.update("""
                UPDATE agent_operations o SET
                    status = CASE WHEN EXISTS (
                        SELECT 1 FROM ilink_outbox_parts p WHERE p.inbox_id = o.inbox_id
                    ) THEN 'READY_TO_SEND' ELSE 'UNKNOWN' END,
                    lease_owner = NULL, lease_until = NULL,
                    failure_code = CASE WHEN EXISTS (
                        SELECT 1 FROM ilink_outbox_parts p WHERE p.inbox_id = o.inbox_id
                    ) THEN NULL ELSE 'LEASE_EXPIRED' END
                WHERE o.status = 'RUNNING' AND o.lease_until < ?
                """, Timestamp.from(now));
        return updated == null ? 0 : updated;
    }

    private static String operationId(long inboxId) { return "ilink-inbox-" + inboxId; }
}
