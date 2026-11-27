package com.example.ykdsummer.reminder.persistence;

import com.example.ykdsummer.persistence.ManagedInstanceScope;
import java.time.Instant;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Stores opaque iLink context tokens without exposing them through logs or admin APIs. */
@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcILinkReplyContextPersistence implements ILinkReplyContextPersistence {
    private final JdbcTemplate jdbc;

    public JdbcILinkReplyContextPersistence(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void save(String externalUserId, String contextToken) {
        save(externalUserId, contextToken, Instant.now());
    }

    @Override
    public void save(String externalUserId, String contextToken, Instant observedAt) {
        if (blank(externalUserId) || blank(contextToken)) return;
        Instant timestamp = observedAt == null ? Instant.now() : observedAt;
        ManagedInstanceScope scope = ManagedInstanceScope.parse(externalUserId);
        Long platformUserId = scope.resolvePlatformUserId(jdbc);
        jdbc.update("""
                INSERT INTO ilink_reply_contexts(external_user_id, platform_user_id, instance_id, context_token, observed_at)
                VALUES (?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE platform_user_id = COALESCE(VALUES(platform_user_id), platform_user_id),
                    instance_id = COALESCE(VALUES(instance_id), instance_id), context_token = VALUES(context_token),
                    observed_at = VALUES(observed_at), updated_at = CURRENT_TIMESTAMP
                """, externalUserId, platformUserId, scope.instanceId(), contextToken,
                java.sql.Timestamp.from(timestamp));
    }

    @Override
    public Optional<String> find(String externalUserId) {
        return findSnapshot(externalUserId).map(ILinkReplyContextPersistence.StoredContext::contextToken);
    }

    @Override
    public Optional<ILinkReplyContextPersistence.StoredContext> findSnapshot(String externalUserId) {
        if (blank(externalUserId)) return Optional.empty();
        try {
            return jdbc.query("""
                    SELECT context_token, observed_at
                    FROM ilink_reply_contexts
                    WHERE external_user_id = ?
                    """, rs -> {
                if (!rs.next()) return Optional.empty();
                String token = rs.getString("context_token");
                if (blank(token)) return Optional.empty();
                java.sql.Timestamp observedAt = rs.getTimestamp("observed_at");
                return Optional.of(new ILinkReplyContextPersistence.StoredContext(
                        token, observedAt == null ? Instant.EPOCH : observedAt.toInstant()));
            }, externalUserId);
        } catch (EmptyResultDataAccessException ignored) {
            return Optional.empty();
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
