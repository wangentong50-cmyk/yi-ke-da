package com.example.ykdsummer.persistence;

import com.example.ykdsummer.ai.service.TemporaryGarmentSessionPersistence;
import com.example.ykdsummer.fashion.identity.FashionUserScope;
import com.example.ykdsummer.fashion.identity.FashionUserScopeResolver;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

/** MySQL checkpoint for per-user short-lived temporary garment analysis and candidate sessions. */
@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcTemporaryGarmentSessionPersistence implements TemporaryGarmentSessionPersistence {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final FashionUserScopeResolver scopes;

    public JdbcTemporaryGarmentSessionPersistence(
            JdbcTemplate jdbc, TransactionTemplate transactions, FashionUserScopeResolver scopes
    ) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.scopes = scopes;
    }

    @Override
    public Optional<Snapshot> load(String userId, Instant now) {
        FashionUserScope scope = scopes.resolve(userId);
        return jdbc.query("""
                SELECT snapshot_json, session_id, state, anchor_reference_id, anchor_asset_id,
                    anchor_asset_version, candidate_order_json, selected_candidate_json, expires_at
                FROM temporary_garment_selection_sessions
                WHERE app_user_id = ? AND expires_at > ?
                """, (rs, row) -> new Snapshot(
                rs.getString("snapshot_json"), rs.getString("session_id"), rs.getString("state"),
                rs.getString("anchor_reference_id"), rs.getString("anchor_asset_id"),
                rs.getInt("anchor_asset_version"), rs.getString("candidate_order_json"),
                rs.getString("selected_candidate_json"), rs.getTimestamp("expires_at").toInstant()),
                scope.appUserId(), Timestamp.from(now)).stream().findFirst();
    }

    @Override
    public void save(String userId, Snapshot snapshot) {
        if (snapshot == null || snapshot.expiresAt() == null || !snapshot.expiresAt().isAfter(Instant.now())) {
            delete(userId);
            return;
        }
        FashionUserScope scope = scopes.resolve(userId);
        transactions.executeWithoutResult(status -> jdbc.update("""
                INSERT INTO temporary_garment_selection_sessions(
                    id, app_user_id, instance_id, session_id, state, anchor_reference_id,
                    anchor_asset_id, anchor_asset_version, candidate_order_json,
                    selected_candidate_json, snapshot_json, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE instance_id = VALUES(instance_id), session_id = VALUES(session_id),
                    state = VALUES(state), anchor_reference_id = VALUES(anchor_reference_id),
                    anchor_asset_id = VALUES(anchor_asset_id), anchor_asset_version = VALUES(anchor_asset_version),
                    candidate_order_json = VALUES(candidate_order_json),
                    selected_candidate_json = VALUES(selected_candidate_json),
                    snapshot_json = VALUES(snapshot_json), expires_at = VALUES(expires_at),
                    updated_at = CURRENT_TIMESTAMP(6)
                """, UUID.randomUUID().toString(), scope.appUserId(), scope.instanceId(),
                emptyToNull(snapshot.sessionId()), safe(snapshot.state()),
                emptyToNull(snapshot.anchorReferenceId()), emptyToNull(snapshot.anchorAssetId()),
                snapshot.anchorVersion(), snapshot.candidateOrderJson(), snapshot.selectedCandidateJson(),
                snapshot.payloadJson(), Timestamp.from(snapshot.expiresAt())));
    }

    @Override
    public void delete(String userId) {
        FashionUserScope scope = scopes.resolve(userId);
        jdbc.update("DELETE FROM temporary_garment_selection_sessions WHERE app_user_id = ?", scope.appUserId());
    }

    private static String safe(String value) {
        return value == null || value.isBlank() ? "REFERENCE_ONLY" : value.replace('\u0000', ' ').strip();
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
