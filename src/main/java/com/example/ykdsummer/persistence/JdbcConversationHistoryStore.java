package com.example.ykdsummer.persistence;

import com.example.ykdsummer.ai.model.ConversationMessage;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcConversationHistoryStore implements ConversationHistoryStore {
    private static final Logger log = LoggerFactory.getLogger(JdbcConversationHistoryStore.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public JdbcConversationHistoryStore(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    @Override
    public List<ConversationMessage> load(String userId, int limit) {
        if (limit < 1 || userId == null || userId.isBlank()) return List.of();
        try {
            List<ConversationMessage> newestFirst = jdbc.query("""
                    SELECT m.role, m.content
                    FROM chat_messages m
                    JOIN chat_conversations c ON c.id = m.conversation_id
                    WHERE c.external_user_id = ?
                        AND m.memory_epoch = c.memory_epoch
                        AND m.created_at >= DATE_SUB(CURRENT_TIMESTAMP, INTERVAL 90 DAY)
                    ORDER BY m.id DESC
                    LIMIT ?
                    """, (rs, row) -> new ConversationMessage(
                    ConversationMessage.Role.valueOf(rs.getString("role")), rs.getString("content")), userId, limit);
            List<ConversationMessage> chronological = new ArrayList<>(newestFirst);
            java.util.Collections.reverse(chronological);
            return List.copyOf(chronological);
        } catch (RuntimeException exception) {
            log.warn("Could not load persisted conversation, user={}", anonymize(userId), exception);
            return List.of();
        }
    }

    @Override
    public void appendTurn(String userId, ConversationMessage userMessage, ConversationMessage assistantMessage) {
        if (userId == null || userId.isBlank() || userMessage == null || assistantMessage == null) return;
        try {
            transactions.executeWithoutResult(status -> {
                long conversationId = conversationId(userId, ManagedInstanceScope.parse(userId));
                Long epoch = jdbc.queryForObject("SELECT memory_epoch FROM chat_conversations WHERE id = ? FOR UPDATE", Long.class, conversationId);
                jdbc.batchUpdate("INSERT INTO chat_messages(conversation_id, role, content, direction, message_kind, memory_epoch) VALUES (?, ?, ?, ?, 'TEXT', ?)", List.of(
                        new Object[]{conversationId, userMessage.role().name(), userMessage.text(), direction(userMessage), epoch},
                        new Object[]{conversationId, assistantMessage.role().name(), assistantMessage.text(), direction(assistantMessage), epoch}
                ));
            });
        } catch (RuntimeException exception) {
            log.warn("Could not persist conversation turn, user={}", anonymize(userId), exception);
        }
    }

    @Override
    public void appendAssistantImage(
            String userId, String description, String taskId, String assetId, int assetVersion
    ) {
        if (userId == null || userId.isBlank() || taskId == null || taskId.isBlank()) return;
        try {
            long conversationId = conversationId(userId, ManagedInstanceScope.parse(userId));
            jdbc.update("""
                    INSERT INTO chat_messages(
                        conversation_id, role, content, direction, message_kind,
                        task_id, media_asset_id, memory_epoch)
                    SELECT c.id, 'ASSISTANT', ?, 'OUTBOUND', 'IMAGE', ?, ?, c.memory_epoch
                    FROM chat_conversations c WHERE c.id = ? AND (c.memory_cleared_at IS NULL OR EXISTS (
                        SELECT 1 FROM async_tasks t WHERE t.task_id = ? AND t.external_user_id = c.external_user_id
                            AND t.created_at > c.memory_cleared_at))
                    """, clean(description) + " [assetVersion=" + Math.max(0, assetVersion) + "]",
                    clean(taskId), clean(assetId), conversationId, clean(taskId));
        } catch (RuntimeException exception) {
            log.warn("Could not persist assistant image delivery, user={}, task={}",
                    anonymize(userId), clean(taskId), exception);
        }
    }

    @Override
    public void clear(String userId) {
        if (userId == null || userId.isBlank()) return;
        transactions.executeWithoutResult(status -> {
            jdbc.update("""
                    UPDATE chat_conversations SET memory_epoch = memory_epoch + 1,
                        summary_revision = summary_revision + 1, memory_cleared_at = CURRENT_TIMESTAMP(6)
                    WHERE external_user_id = ?
                    """, userId);
            jdbc.update("""
                    DELETE s FROM chat_context_summaries s JOIN chat_conversations c ON c.id = s.conversation_id
                    WHERE c.external_user_id = ?
                    """, userId);
            jdbc.update("""
                    DELETE m FROM chat_messages m
                    JOIN chat_conversations c ON c.id = m.conversation_id
                    WHERE c.external_user_id = ?
                    """, userId);
        });
    }

    public long ensureConversation(String userId) {
        if (userId == null || userId.isBlank() || "unknown".equals(userId) || "anonymous".equals(userId)) {
            throw new IllegalArgumentException("Authenticated conversation user is required");
        }
        return conversationId(userId, ManagedInstanceScope.parse(userId));
    }

    private long conversationId(String userId, ManagedInstanceScope scope) {
        Long platformUserId = scope.resolvePlatformUserId(jdbc);
        jdbc.update("""
                INSERT INTO app_users(external_user_id, platform_user_id, instance_id) VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE last_seen_at = CURRENT_TIMESTAMP,
                    platform_user_id = COALESCE(VALUES(platform_user_id), platform_user_id),
                    instance_id = COALESCE(VALUES(instance_id), instance_id)
                """, userId, platformUserId, scope.instanceId());
        jdbc.update("""
                INSERT INTO chat_conversations(external_user_id, platform_user_id, instance_id) VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE platform_user_id = COALESCE(VALUES(platform_user_id), platform_user_id),
                    instance_id = COALESCE(VALUES(instance_id), instance_id), updated_at = CURRENT_TIMESTAMP
                """, userId, platformUserId, scope.instanceId());
        Long id = jdbc.queryForObject("SELECT id FROM chat_conversations WHERE external_user_id = ?", Long.class, userId);
        if (id == null) throw new IllegalStateException("Conversation row was not created");
        return id;
    }

    private static String direction(ConversationMessage message) {
        return switch (message.role()) {
            case USER -> "INBOUND";
            case ASSISTANT -> "OUTBOUND";
        };
    }

    private static String anonymize(String userId) {
        return Integer.toHexString(userId.hashCode());
    }

    private static String clean(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').replace('\n', ' ').strip();
    }
}
