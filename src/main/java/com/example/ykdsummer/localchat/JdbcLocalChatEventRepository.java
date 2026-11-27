package com.example.ykdsummer.localchat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;

/** MySQL event log for asynchronous browser results, with duplicate delivery suppression. */
@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcLocalChatEventRepository implements LocalChatEventRepository {
    private static final Duration RETENTION = Duration.ofDays(30);
    private final JdbcTemplate jdbc;

    public JdbcLocalChatEventRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public LocalChatEventStore.LocalChatEvent append(
            String userId, String eventKey, String type, String taskId, String text,
            String assetId, int assetVersion, Instant createdAt
    ) {
        String key = digest(userId + "\n" + eventKey);
        Instant expiresAt = createdAt.plus(RETENTION);
        jdbc.update("""
                INSERT INTO local_chat_events(event_key, scoped_user_id, event_type, task_id, text_content,
                    asset_id, asset_version, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE id = LAST_INSERT_ID(id)
                """, key, userId, type, bounded(taskId, 191), bounded(text, 4000), bounded(assetId, 128),
                assetVersion, Timestamp.from(createdAt), Timestamp.from(expiresAt));
        return jdbc.queryForObject("""
                SELECT id, event_key, event_type, task_id, text_content, asset_id, asset_version, created_at
                FROM local_chat_events WHERE event_key = ?
                """, JdbcLocalChatEventRepository::map, key);
    }

    @Override
    public List<LocalChatEventStore.LocalChatEvent> after(String userId, long cursor) {
        return jdbc.query("""
                SELECT id, event_key, event_type, task_id, text_content, asset_id, asset_version, created_at
                FROM local_chat_events
                WHERE scoped_user_id = ? AND id > ? AND expires_at > CURRENT_TIMESTAMP(6)
                ORDER BY id LIMIT 100
                """, JdbcLocalChatEventRepository::map, userId, Math.max(0, cursor));
    }

    @Override
    public void clear(String userId) {
        jdbc.update("DELETE FROM local_chat_events WHERE scoped_user_id = ?", userId);
    }

    @Scheduled(fixedDelayString = "${app.local-chat.event-cleanup-interval:1h}",
            initialDelayString = "${app.local-chat.event-cleanup-initial-delay:5m}")
    public void purgeExpired() {
        jdbc.update("DELETE FROM local_chat_events WHERE expires_at <= CURRENT_TIMESTAMP(6) LIMIT 1000");
    }

    private static LocalChatEventStore.LocalChatEvent map(ResultSet rs, int row) throws SQLException {
        return new LocalChatEventStore.LocalChatEvent(rs.getLong("id"), rs.getString("event_key"),
                rs.getString("event_type"), rs.getString("task_id"), rs.getString("text_content"),
                rs.getString("asset_id"), rs.getInt("asset_version"), rs.getTimestamp("created_at").toInstant());
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static String bounded(String value, int max) {
        String safe = value == null ? "" : value.replace('\u0000', ' ').replace('\n', ' ').strip();
        return safe.length() <= max ? safe : safe.substring(0, max);
    }
}
