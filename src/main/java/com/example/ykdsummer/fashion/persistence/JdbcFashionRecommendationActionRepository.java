package com.example.ykdsummer.fashion.persistence;

import com.example.ykdsummer.fashion.identity.FashionUserScope;
import com.example.ykdsummer.fashion.identity.FashionUserScopeResolver;
import com.example.ykdsummer.fashion.domain.FashionRequestedResultCount;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

/** JDBC persistence for recommendation action state; all mutations are user-scoped and idempotent by state. */
@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcFashionRecommendationActionRepository implements FashionRecommendationActionRepository {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final FashionUserScopeResolver scopes;
    private final ObjectMapper objectMapper;

    public JdbcFashionRecommendationActionRepository(
            JdbcTemplate jdbc,
            TransactionTemplate transactions,
            FashionUserScopeResolver scopes,
            ObjectMapper objectMapper
    ) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.scopes = scopes;
        this.objectMapper = objectMapper;
    }

    @Override
    public void open(String externalUserId, String recommendationId, Instant expiresAt) {
        replaceActive(externalUserId, recommendationId, "AWAITING_OPTION_SELECTION", expiresAt);
    }

    @Override
    public void awaitExternalPermission(String externalUserId, String recommendationId, Instant expiresAt) {
        replaceActive(externalUserId, recommendationId, "AWAITING_EXTERNAL_PERMISSION", expiresAt);
    }

    private void replaceActive(
            String externalUserId, String recommendationId, String nextStatus, Instant expiresAt
    ) {
        FashionUserScope scope = scopes.resolve(externalUserId);
        Instant expiry = expiry(expiresAt);
        transactions.executeWithoutResult(status -> {
            jdbc.update("""
                    UPDATE fashion_recommendation_pending_actions
                    SET action_status = 'CANCELLED', updated_at = CURRENT_TIMESTAMP(6)
                    WHERE app_user_id = ? AND action_status IN (
                        'AWAITING_OPTION_SELECTION', 'AWAITING_EXTERNAL_PERMISSION',
                        'AWAITING_TRY_ON_CONFIRMATION', 'TRY_ON_CONFIRMED', 'TRY_ON_RUNNING')
                    """, scope.appUserId());
            jdbc.update("""
                    INSERT INTO fashion_recommendation_pending_actions(
                        id, app_user_id, instance_id, recommendation_run_id, action_status,
                        selected_item_ids_json, source_scope, expires_at)
                    VALUES (?, ?, ?, ?, ?, JSON_ARRAY(), 'PERSONAL_WARDROBE', ?)
                    """, UUID.randomUUID().toString(), scope.appUserId(), scope.instanceId(),
                    recommendationId, nextStatus, Timestamp.from(expiry));
        });
    }

    @Override
    public java.util.Optional<PersistedAction> latest(String externalUserId) {
        FashionUserScope scope = scopes.resolve(externalUserId);
        return jdbc.query("""
                SELECT recommendation_run_id, action_status, selected_option_id, selected_option_rank,
                    selected_item_ids_json, expires_at
                FROM fashion_recommendation_pending_actions
                WHERE app_user_id = ? AND expires_at > CURRENT_TIMESTAMP(6)
                    AND action_status IN ('AWAITING_OPTION_SELECTION', 'AWAITING_EXTERNAL_PERMISSION',
                        'AWAITING_TRY_ON_CONFIRMATION', 'TRY_ON_CONFIRMED', 'TRY_ON_RUNNING')
                ORDER BY updated_at DESC, id DESC LIMIT 1
                """, (rs, row) -> new PersistedAction(rs.getString("recommendation_run_id"),
                rs.getString("action_status"), rs.getString("selected_option_id"),
                rs.getInt("selected_option_rank"), readIds(rs.getString("selected_item_ids_json")),
                rs.getTimestamp("expires_at").toInstant()), scope.appUserId()).stream().findFirst();
    }

    @Override
    public void select(String externalUserId, String recommendationId, String optionId, int optionRank,
                       Set<Long> itemIds, Instant expiresAt) {
        FashionUserScope scope = scopes.resolve(externalUserId);
        jdbc.update("""
                UPDATE fashion_recommendation_pending_actions
                SET action_status = 'AWAITING_TRY_ON_CONFIRMATION', selected_option_id = ?, selected_option_rank = ?,
                    selected_item_ids_json = ?, expires_at = ?, updated_at = CURRENT_TIMESTAMP(6)
                WHERE app_user_id = ? AND recommendation_run_id = ? AND action_status = 'AWAITING_OPTION_SELECTION'
                    AND expires_at > CURRENT_TIMESTAMP(6)
                """, optionId,
                Math.max(1, Math.min(optionRank, FashionRequestedResultCount.MAX_LIMIT)), jsonIds(itemIds),
                Timestamp.from(expiry(expiresAt)), scope.appUserId(), recommendationId);
    }

    @Override
    public void confirmTryOn(String externalUserId, String recommendationId, Instant at) {
        updateStatus(externalUserId, recommendationId, "AWAITING_TRY_ON_CONFIRMATION", "TRY_ON_CONFIRMED", at);
    }

    @Override
    public void markTryOnRunning(String externalUserId, String recommendationId, Instant at) {
        updateStatus(externalUserId, recommendationId, "TRY_ON_CONFIRMED", "TRY_ON_RUNNING", at);
    }

    @Override
    public void clear(String externalUserId) {
        FashionUserScope scope = scopes.resolve(externalUserId);
        jdbc.update("""
                UPDATE fashion_recommendation_pending_actions
                SET action_status = 'CANCELLED', updated_at = CURRENT_TIMESTAMP(6)
                WHERE app_user_id = ? AND action_status IN (
                    'AWAITING_OPTION_SELECTION', 'AWAITING_EXTERNAL_PERMISSION',
                    'AWAITING_TRY_ON_CONFIRMATION', 'TRY_ON_CONFIRMED', 'TRY_ON_RUNNING')
                """, scope.appUserId());
    }

    private void updateStatus(String externalUserId, String recommendationId, String from, String to, Instant at) {
        FashionUserScope scope = scopes.resolve(externalUserId);
        jdbc.update("""
                UPDATE fashion_recommendation_pending_actions
                SET action_status = ?, updated_at = ?
                WHERE app_user_id = ? AND recommendation_run_id = ? AND action_status = ?
                    AND expires_at > CURRENT_TIMESTAMP(6)
                """, to, Timestamp.from(at == null ? Instant.now() : at), scope.appUserId(), recommendationId, from);
    }

    private String jsonIds(Set<Long> itemIds) {
        try {
            return objectMapper.writeValueAsString(itemIds == null ? Set.of() : itemIds);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("Could not serialize recommendation selection", exception);
        }
    }

    private Set<Long> readIds(String value) {
        try {
            if (value == null || value.isBlank()) return Set.of();
            return objectMapper.readValue(value, new TypeReference<Set<Long>>() { }).stream()
                    .filter(id -> id != null && id > 0).collect(Collectors.toUnmodifiableSet());
        } catch (JsonProcessingException exception) {
            return Set.of();
        }
    }

    private static Instant expiry(Instant value) {
        Instant fallback = Instant.now().plusSeconds(30 * 60L);
        return value == null || value.isBefore(Instant.now()) ? fallback : value;
    }
}
