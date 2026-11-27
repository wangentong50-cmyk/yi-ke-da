package com.example.ykdsummer.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.morningwn.protocol.MessageItem;
import io.github.morningwn.protocol.WeixinMessage;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.ArrayList;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

/** MySQL inbox boundary: a callback is accepted only after its payload is durable. */
@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcILinkInboxStore {
    private static final Set<String> NON_BATCH_COMMANDS = Set.of("帮助", "状态", "清空");
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ObjectMapper mapper;

    public JdbcILinkInboxStore(JdbcTemplate jdbc, TransactionTemplate transactions, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.mapper = mapper;
    }

    public Accepted accept(String instanceId, String scopedUserId, WeixinMessage message) {
        if (instanceId == null || instanceId.isBlank() || scopedUserId == null || scopedUserId.isBlank()
                || message == null || message.messageId() == null) {
            throw new IllegalArgumentException("Durable iLink inbox requires instance, user and message ID");
        }
        String payload;
        try {
            payload = mapper.writeValueAsString(message);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("Inbound message cannot be serialized", failure);
        }
        try {
            jdbc.update("""
                    INSERT INTO ilink_inbox(instance_id, message_id, scoped_user_id, payload_json)
                    VALUES (?, ?, ?, ?)
                    """, instanceId, message.messageId().toString(), scopedUserId, payload);
            return new Accepted(id(instanceId, message.messageId().toString()), true);
        } catch (DuplicateKeyException duplicate) {
            return new Accepted(id(instanceId, message.messageId().toString()), false);
        }
    }

    /** Claim in user order; ready outbox work resumes, while ambiguous pre-outbox work is quarantined. */
    public List<Claimed> claimDue(String instanceId, String workerId, Instant now, Duration lease, int limit) {
        if (instanceId == null || instanceId.isBlank() || workerId == null || workerId.isBlank()
                || now == null || lease == null || lease.isNegative() || lease.isZero()) {
            throw new IllegalArgumentException("Invalid inbox lease request");
        }
        int bounded = Math.max(1, Math.min(limit, 50));
        // A RUNNING row may have completed its tools and persisted outbox parts. Resume that send;
        // without an outbox checkpoint the tool outcome is ambiguous, so never replay the whole turn.
        jdbc.update("""
                UPDATE ilink_inbox i SET status = CASE WHEN EXISTS (
                        SELECT 1 FROM ilink_outbox_parts p WHERE p.inbox_id = i.id
                    ) THEN 'READY_TO_SEND' ELSE 'UNKNOWN' END,
                    lease_owner = NULL, lease_until = NULL,
                    completed_at = CASE WHEN EXISTS (
                        SELECT 1 FROM ilink_outbox_parts p WHERE p.inbox_id = i.id
                    ) THEN NULL ELSE CURRENT_TIMESTAMP END
                WHERE i.instance_id = ? AND i.status = 'RUNNING' AND i.lease_until < ?
                """, instanceId, Timestamp.from(now));
        jdbc.update("""
                UPDATE ilink_inbox child JOIN ilink_inbox parent ON child.batch_parent_id = parent.id
                SET child.status = parent.status, child.completed_at = parent.completed_at,
                    child.lease_owner = NULL, child.lease_until = NULL
                WHERE child.status = 'BATCHED' AND parent.status IN ('ACCEPTED', 'FAILED', 'UNKNOWN')
                """);
        List<Claimed> claimed = transactions.execute(status -> {
            List<Claimed> selected = jdbc.query("""
                    SELECT i.id, i.payload_json, i.attempts
                    FROM ilink_inbox i
                    WHERE i.instance_id = ?
                      AND i.next_attempt_at <= ?
                      AND i.status IN ('RECEIVED', 'READY_TO_SEND', 'WAITING_IMAGE')
                      AND NOT EXISTS (
                            SELECT 1 FROM ilink_inbox earlier
                          WHERE earlier.scoped_user_id = i.scoped_user_id
                            AND earlier.id < i.id
                            AND earlier.status NOT IN ('ACCEPTED', 'FAILED', 'UNKNOWN')
                      )
                    ORDER BY i.id
                    LIMIT ? FOR UPDATE SKIP LOCKED
                    """, (rs, rowNumber) -> map(rs), instanceId, Timestamp.from(now), bounded);
            Instant leaseUntil = now.plus(lease);
            for (Claimed item : selected) {
                jdbc.update("""
                        UPDATE ilink_inbox SET status = 'RUNNING', lease_owner = ?, lease_until = ?, attempts = attempts + 1
                        WHERE id = ?
                        """, workerId, Timestamp.from(leaseUntil), item.id());
            }
            return selected.stream().map(item -> new Claimed(item.id(), item.message(), item.attempt(), workerId)).toList();
        });
        return claimed == null ? List.of() : List.copyOf(claimed);
    }

    /** Folds adjacent text and a following image into one durable turn, even if iLink delivers text first. */
    public Claimed collectTextBatch(Claimed primary, Duration quietPeriod, Duration maxWait) {
        if (primary == null || !batchableText(primary.message())) return primary;
        return collectAdjacentTextBatch(primary, quietPeriod, maxWait, false, true);
    }

    /** After an image is analyzed, attach text that arrived before its first reply is committed. */
    public Claimed collectImageFollowUp(Claimed primary, Duration quietPeriod, Duration maxWait) {
        if (primary == null || !imageOnly(primary.message())) return primary;
        return collectAdjacentTextBatch(primary, quietPeriod, maxWait, true, false);
    }

    /** A distinct iLink message ID can still be a human retry of an already delivered request. */
    public boolean recentlyDeliveredExactText(Claimed current, Duration window) {
        String currentText = singleText(current == null ? null : current.message());
        if (currentText.isBlank()) return false;
        Duration bounded = positive(window, Duration.ofSeconds(90));
        List<String> previous = jdbc.query("""
                SELECT prior.payload_json FROM ilink_inbox prior
                JOIN ilink_inbox current ON current.instance_id = prior.instance_id
                    AND current.scoped_user_id = prior.scoped_user_id
                WHERE current.id = ? AND prior.id < current.id
                    AND prior.status = 'ACCEPTED' AND prior.batch_parent_id IS NULL
                    AND prior.completed_at >= DATE_SUB(CURRENT_TIMESTAMP, INTERVAL ? SECOND)
                    AND EXISTS (SELECT 1 FROM ilink_outbox_parts part
                        WHERE part.inbox_id = prior.id AND part.status = 'PLATFORM_ACCEPTED')
                ORDER BY prior.id DESC LIMIT 10
                """, (rs, row) -> rs.getString("payload_json"),
                current.id(), Math.max(1L, bounded.toSeconds()));
        for (String payload : previous) {
            if (currentText.equals(singleText(decode(payload)))) return true;
        }
        return false;
    }

    private Claimed collectAdjacentTextBatch(
            Claimed primary, Duration quietPeriod, Duration maxWait,
            boolean waitFromCall, boolean includeFollowingImages
    ) {
        Duration quiet = positive(quietPeriod, Duration.ofSeconds(2));
        Duration boundedWait = positive(maxWait, Duration.ofSeconds(15));
        BatchRoot root = jdbc.query("""
                SELECT instance_id, scoped_user_id, received_at
                FROM ilink_inbox WHERE id = ? AND status = 'RUNNING' AND lease_owner = ?
                """, rs -> rs.next() ? new BatchRoot(rs.getString("instance_id"),
                rs.getString("scoped_user_id"), rs.getTimestamp("received_at").toInstant()) : null,
                primary.id(), primary.leaseOwner());
        if (root == null || hasOutbox(primary.id())) return primary;

        Instant waitStarted = Instant.now();
        Instant deadline = waitStarted.plus(boundedWait);
        Instant childCutoff = waitFromCall ? deadline : root.receivedAt().plus(boundedWait);
        while (Instant.now().isBefore(deadline)) {
            Timestamp latest = jdbc.queryForObject("""
                    SELECT MAX(received_at) FROM ilink_inbox
                    WHERE instance_id = ? AND scoped_user_id = ? AND id > ? AND status = 'RECEIVED'
                      AND received_at <= ?
                    """, Timestamp.class, root.instanceId(), root.scopedUserId(), primary.id(),
                    Timestamp.from(childCutoff));
            Instant lastArrival = latest == null
                    ? (waitFromCall ? waitStarted : root.receivedAt()) : latest.toInstant();
            Instant quietAt = lastArrival.plus(quiet);
            Instant now = Instant.now();
            if (!now.isBefore(quietAt)) break;
            long sleepMillis = Math.max(1L, Math.min(Duration.between(now, quietAt).toMillis(),
                    Duration.between(now, deadline).toMillis()));
            try {
                Thread.sleep(sleepMillis);
            } catch (InterruptedException interruption) {
                Thread.currentThread().interrupt();
                return primary;
            }
        }

        WeixinMessage combined = transactions.execute(status -> {
            if (hasOutbox(primary.id())) return primary.message();
            List<BatchChild> children = jdbc.query("""
                    SELECT id, payload_json FROM ilink_inbox
                    WHERE instance_id = ? AND scoped_user_id = ? AND id > ? AND status = 'RECEIVED'
                      AND received_at <= ?
                    ORDER BY id LIMIT 50 FOR UPDATE SKIP LOCKED
                    """, (rs, row) -> new BatchChild(rs.getLong("id"), decode(rs.getString("payload_json"))),
                    root.instanceId(), root.scopedUserId(), primary.id(),
                    Timestamp.from(childCutoff));
            List<BatchChild> batch = new ArrayList<>();
            WeixinMessage last = primary.message();
            for (BatchChild child : children) {
                if (!batchableText(child.message())
                        && !(includeFollowingImages && imageOnly(child.message()))) break;
                batch.add(child);
                last = child.message();
            }
            if (batch.isEmpty()) return primary.message();
            try {
                ObjectNode parent = mapper.valueToTree(primary.message());
                ArrayNode combinedItems = mapper.createArrayNode();
                appendItems(combinedItems, primary.message());
                for (BatchChild child : batch) appendItems(combinedItems, child.message());
                parent.set("item_list", combinedItems);
                JsonNode lastMessage = mapper.valueToTree(last);
                parent.set("context_token", lastMessage.path("context_token").deepCopy());
                parent.set("create_time_ms", lastMessage.path("create_time_ms").deepCopy());
                WeixinMessage merged = mapper.treeToValue(parent, WeixinMessage.class);
                jdbc.update("UPDATE ilink_inbox SET payload_json = ? WHERE id = ? AND status = 'RUNNING' AND lease_owner = ?",
                        mapper.writeValueAsString(merged), primary.id(), primary.leaseOwner());
                for (BatchChild child : batch) {
                    jdbc.update("""
                            UPDATE ilink_inbox SET status = 'BATCHED', batch_parent_id = ?
                            WHERE id = ? AND status = 'RECEIVED'
                            """, primary.id(), child.id());
                }
                return merged;
            } catch (JsonProcessingException failure) {
                throw new IllegalStateException("Text batch could not be serialized", failure);
            }
        });
        return combined == null || combined == primary.message() ? primary
                : new Claimed(primary.id(), combined, primary.attempt(), primary.leaseOwner());
    }

    public boolean extendLease(long id, String workerId, Instant leaseUntil) {
        int inboxUpdated = jdbc.update("""
                UPDATE ilink_inbox SET lease_until = ?
                WHERE id = ? AND status = 'RUNNING' AND lease_owner = ?
                """, Timestamp.from(leaseUntil), id, workerId);
        if (inboxUpdated == 1) {
            jdbc.update("""
                    UPDATE ilink_outbox_parts SET lease_until = ?
                    WHERE inbox_id = ? AND status = 'SENDING' AND lease_owner = ?
                    """, Timestamp.from(leaseUntil), id, workerId);
            jdbc.update("""
                    UPDATE agent_operations SET lease_until = ?
                    WHERE inbox_id = ? AND status = 'RUNNING' AND lease_owner = ?
                    """, Timestamp.from(leaseUntil), id, workerId);
        }
        return inboxUpdated == 1;
    }

    public boolean complete(long id, String workerId, String finalStatus) {
        if (!List.of("ACCEPTED", "FAILED", "WAITING_IMAGE", "READY_TO_SEND", "UNKNOWN").contains(finalStatus)) {
            throw new IllegalArgumentException("Invalid inbox completion status");
        }
        Boolean completed = transactions.execute(status -> {
            int updated = jdbc.update("""
                    UPDATE ilink_inbox SET status = ?, lease_owner = NULL, lease_until = NULL,
                        completed_at = CASE WHEN ? IN ('ACCEPTED', 'FAILED', 'UNKNOWN') THEN CURRENT_TIMESTAMP ELSE NULL END,
                        next_attempt_at = CASE WHEN ? = 'WAITING_IMAGE'
                            THEN DATE_ADD(CURRENT_TIMESTAMP, INTERVAL 30 SECOND) ELSE next_attempt_at END
                    WHERE id = ? AND status = 'RUNNING' AND lease_owner = ?
                    """, finalStatus, finalStatus, finalStatus, id, workerId);
            if (updated == 1) {
                jdbc.update("""
                        UPDATE ilink_inbox SET status = ?, lease_owner = NULL, lease_until = NULL,
                            completed_at = CASE WHEN ? IN ('ACCEPTED', 'FAILED', 'UNKNOWN')
                                THEN CURRENT_TIMESTAMP ELSE NULL END
                        WHERE batch_parent_id = ? AND status = 'BATCHED'
                        """, finalStatus, finalStatus, id);
            }
            return updated == 1;
        });
        return Boolean.TRUE.equals(completed);
    }

    public boolean retry(long id, String workerId, Instant nextAttemptAt) {
        return jdbc.update("""
                UPDATE ilink_inbox SET status = 'RECEIVED', lease_owner = NULL, lease_until = NULL,
                    next_attempt_at = ?
                WHERE id = ? AND status = 'RUNNING' AND lease_owner = ?
                """, Timestamp.from(nextAttemptAt), id, workerId) == 1;
    }

    private long id(String instanceId, String messageId) {
        Long id = jdbc.queryForObject("""
                SELECT id FROM ilink_inbox WHERE instance_id = ? AND message_id = ?
                """, Long.class, instanceId, messageId);
        if (id == null) throw new IllegalStateException("Durable inbox row disappeared");
        return id;
    }

    private Claimed map(ResultSet rs) throws SQLException {
        try {
            return new Claimed(rs.getLong("id"),
                    mapper.readValue(rs.getString("payload_json"), WeixinMessage.class),
                    rs.getInt("attempts") + 1);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Stored inbound message cannot be decoded", failure);
        }
    }

    private WeixinMessage decode(String value) {
        try { return mapper.readValue(value, WeixinMessage.class); }
        catch (JsonProcessingException failure) {
            throw new IllegalStateException("Stored inbound message cannot be decoded", failure);
        }
    }

    private boolean hasOutbox(long inboxId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM ilink_outbox_parts WHERE inbox_id = ?",
                Integer.class, inboxId);
        return count != null && count > 0;
    }

    private static boolean batchableText(WeixinMessage message) {
        if (message == null || message.itemList() == null || message.itemList().isEmpty()) return false;
        StringBuilder text = new StringBuilder();
        for (MessageItem item : message.itemList()) {
            if (item == null || item.textItem() == null || item.textItem().text() == null
                    || item.textItem().text().isBlank()) return false;
            if (!text.isEmpty()) text.append('\n');
            text.append(item.textItem().text().strip());
        }
        return !NON_BATCH_COMMANDS.contains(text.toString().strip());
    }

    private static String singleText(WeixinMessage message) {
        if (message == null || message.itemList() == null || message.itemList().size() != 1) return "";
        MessageItem item = message.itemList().getFirst();
        if (item == null || item.imageItem() != null || item.textItem() == null
                || item.textItem().text() == null) return "";
        String text = item.textItem().text().strip();
        return NON_BATCH_COMMANDS.contains(text) ? "" : text;
    }

    private static boolean imageOnly(WeixinMessage message) {
        return message != null && message.itemList() != null && !message.itemList().isEmpty()
                && message.itemList().stream().allMatch(item ->
                item != null && item.imageItem() != null && item.textItem() == null);
    }

    private void appendItems(ArrayNode target, WeixinMessage message) {
        if (message == null || message.itemList() == null) return;
        for (MessageItem item : message.itemList()) target.add(mapper.valueToTree(item));
    }

    private static Duration positive(Duration value, Duration fallback) {
        return value == null || value.isNegative() || value.isZero() ? fallback : value;
    }

    public record Accepted(long id, boolean inserted) { }
    public record Claimed(long id, WeixinMessage message, int attempt, String leaseOwner) {
        public Claimed(long id, WeixinMessage message, int attempt) { this(id, message, attempt, ""); }
    }
    private record BatchRoot(String instanceId, String scopedUserId, Instant receivedAt) { }
    private record BatchChild(long id, WeixinMessage message) { }
}
