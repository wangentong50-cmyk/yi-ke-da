package com.example.ykdsummer.fashion.persistence;

import com.example.ykdsummer.fashion.domain.WardrobeConfirmationOperation;
import com.example.ykdsummer.fashion.identity.FashionUserScope;
import com.example.ykdsummer.fashion.identity.FashionUserScopeResolver;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** JDBC persistence for successful confirmation receipts. */
@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcFashionWardrobeOperationRepository implements FashionWardrobeOperationRepository {
    private static final String COLUMNS = "operation_id, app_user_id, instance_id, candidate_id, selected_version, "
            + "selected_asset_version_id, wardrobe_item_id, result_summary, created_at, completed_at";

    private final JdbcTemplate jdbc;
    private final FashionUserScopeResolver scopes;

    public JdbcFashionWardrobeOperationRepository(JdbcTemplate jdbc, FashionUserScopeResolver scopes) {
        this.jdbc = jdbc;
        this.scopes = scopes;
    }

    @Override
    public Optional<WardrobeConfirmationOperation> findByOperationId(String externalUserId, String operationId) {
        FashionUserScope scope = scopes.resolve(externalUserId);
        try {
            return Optional.ofNullable(jdbc.queryForObject(
                    "SELECT " + COLUMNS + " FROM fashion_wardrobe_confirmation_operations "
                            + "WHERE app_user_id = ? AND operation_id = ?",
                    (rs, row) -> operation(rs), scope.appUserId(), required(operationId, "operationId")));
        } catch (EmptyResultDataAccessException ignored) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<WardrobeConfirmationOperation> findByCandidate(String externalUserId, String candidateId) {
        FashionUserScope scope = scopes.resolve(externalUserId);
        try {
            return Optional.ofNullable(jdbc.queryForObject(
                    "SELECT " + COLUMNS + " FROM fashion_wardrobe_confirmation_operations "
                            + "WHERE app_user_id = ? AND candidate_id = ?",
                    (rs, row) -> operation(rs), scope.appUserId(), required(candidateId, "candidateId")));
        } catch (EmptyResultDataAccessException ignored) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<WardrobeConfirmationOperation> findByCandidateForUpdate(
            String externalUserId, String candidateId
    ) {
        FashionUserScope scope = scopes.resolve(externalUserId);
        try {
            return Optional.ofNullable(jdbc.queryForObject(
                    "SELECT " + COLUMNS + " FROM fashion_wardrobe_confirmation_operations "
                            + "WHERE app_user_id = ? AND candidate_id = ? FOR UPDATE",
                    (rs, row) -> operation(rs), scope.appUserId(), required(candidateId, "candidateId")));
        } catch (EmptyResultDataAccessException ignored) {
            return Optional.empty();
        }
    }

    @Override
    public Optional<WardrobeConfirmationOperation> findLatest(String externalUserId, Instant createdAfter) {
        FashionUserScope scope = scopes.resolve(externalUserId);
        Instant cutoff = createdAfter == null ? Instant.EPOCH : createdAfter;
        List<WardrobeConfirmationOperation> values = jdbc.query(
                "SELECT " + COLUMNS + " FROM fashion_wardrobe_confirmation_operations "
                        + "WHERE app_user_id = ? AND created_at > ? ORDER BY created_at DESC LIMIT 1",
                (rs, row) -> operation(rs), scope.appUserId(), Timestamp.from(cutoff));
        return values.stream().findFirst();
    }

    @Override
    public void saveSuccessful(String externalUserId, WardrobeConfirmationOperation operation) {
        if (operation == null) throw new IllegalArgumentException("operation is required");
        FashionUserScope scope = scopes.resolve(externalUserId);
        jdbc.update("""
                INSERT INTO fashion_wardrobe_confirmation_operations(
                    operation_id, app_user_id, instance_id, candidate_id, selected_version,
                    selected_asset_version_id, wardrobe_item_id, result_summary, created_at, completed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, operation.operationId(), scope.appUserId(), scope.instanceId(), operation.candidateId(),
                operation.selectedVersion(), operation.selectedAssetVersionId(), operation.wardrobeItemId(),
                operation.resultSummary(), Timestamp.from(operation.createdAt()), Timestamp.from(operation.completedAt()));
    }

    private static WardrobeConfirmationOperation operation(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new WardrobeConfirmationOperation(
                rs.getString("operation_id"),
                rs.getLong("app_user_id"),
                rs.getString("instance_id"),
                rs.getString("candidate_id"),
                rs.getInt("selected_version"),
                rs.getLong("selected_asset_version_id"),
                rs.getLong("wardrobe_item_id"),
                rs.getString("result_summary"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("completed_at").toInstant());
    }

    private static String required(String value, String field) {
        String cleaned = value == null ? "" : value.strip();
        if (cleaned.isBlank()) throw new IllegalArgumentException(field + " is required");
        return cleaned;
    }
}
