package com.example.ykdsummer.fashion.persistence;

import com.example.ykdsummer.fashion.application.WardrobeConfirmationRequest;
import com.example.ykdsummer.fashion.identity.FashionUserScope;
import com.example.ykdsummer.fashion.identity.FashionUserScopeResolver;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** MySQL persistence for restart-safe operation lookup hints. */
@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcFashionWardrobeConfirmationAttemptStore
        implements FashionWardrobeConfirmationAttemptStore {
    private final JdbcTemplate jdbc;
    private final FashionUserScopeResolver scopes;

    public JdbcFashionWardrobeConfirmationAttemptStore(
            JdbcTemplate jdbc, FashionUserScopeResolver scopes
    ) {
        this.jdbc = jdbc;
        this.scopes = scopes;
    }

    @Override
    public void recordPending(String externalUserId, WardrobeConfirmationRequest.Attempt attempt) {
        if (attempt == null || attempt.operationId() == null || attempt.operationId().isBlank()) return;
        FashionUserScope scope = scopes.resolve(required(externalUserId, "externalUserId"));
        jdbc.update("""
                INSERT INTO fashion_wardrobe_confirmation_attempts(
                    operation_id, app_user_id, instance_id, request_id, candidate_id, requested_version,
                    attempt_status, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, 'PENDING', CURRENT_TIMESTAMP(6), CURRENT_TIMESTAMP(6))
                ON DUPLICATE KEY UPDATE
                    request_id = VALUES(request_id),
                    candidate_id = VALUES(candidate_id),
                    requested_version = VALUES(requested_version),
                    attempt_status = CASE WHEN attempt_status = 'RESOLVED'
                        THEN attempt_status ELSE 'PENDING' END,
                    updated_at = CURRENT_TIMESTAMP(6)
                """, attempt.operationId(), scope.appUserId(), scope.instanceId(), attempt.requestId(),
                attempt.candidateId(), requestedVersion(attempt));
    }

    @Override
    public List<WardrobeConfirmationRequest.Attempt> findRecent(
            String externalUserId, Instant updatedAfter, int limit
    ) {
        FashionUserScope scope = scopes.resolve(required(externalUserId, "externalUserId"));
        Instant cutoff = updatedAfter == null ? Instant.EPOCH : updatedAfter;
        int safeLimit = Math.max(1, Math.min(limit, 32));
        return jdbc.query("""
                SELECT operation_id, candidate_id, requested_version, request_id
                FROM fashion_wardrobe_confirmation_attempts
                WHERE app_user_id = ? AND updated_at > ?
                ORDER BY updated_at DESC
                LIMIT ?
                """, (rs, row) -> new WardrobeConfirmationRequest.Attempt(
                        rs.getString("operation_id"), rs.getString("candidate_id"),
                        nullableVersion(rs.getInt("requested_version"), rs.wasNull()),
                        rs.getString("request_id")),
                scope.appUserId(), Timestamp.from(cutoff), safeLimit);
    }

    @Override
    public void markResolved(String externalUserId, String operationId) {
        if (operationId == null || operationId.isBlank()) return;
        FashionUserScope scope = scopes.resolve(required(externalUserId, "externalUserId"));
        jdbc.update("""
                UPDATE fashion_wardrobe_confirmation_attempts
                SET attempt_status = 'RESOLVED', updated_at = CURRENT_TIMESTAMP(6)
                WHERE app_user_id = ? AND operation_id = ?
                """, scope.appUserId(), operationId.strip());
    }

    private static Integer nullableVersion(int value, boolean wasNull) {
        return wasNull || value < 1 ? null : value;
    }

    private static Integer requestedVersion(WardrobeConfirmationRequest.Attempt attempt) {
        return attempt.version() == null || attempt.version() < 1 ? null : attempt.version();
    }

    private static String required(String value, String field) {
        String result = value == null ? "" : value.strip();
        if (result.isBlank()) throw new IllegalArgumentException(field + " is required");
        return result;
    }
}
