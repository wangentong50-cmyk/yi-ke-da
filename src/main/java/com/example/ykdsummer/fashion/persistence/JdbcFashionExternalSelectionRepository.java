package com.example.ykdsummer.fashion.persistence;

import com.example.ykdsummer.fashion.identity.FashionUserScope;
import com.example.ykdsummer.fashion.identity.FashionUserScopeResolver;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

/** JDBC persistence for a user's short-lived external candidate anchor. */
@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcFashionExternalSelectionRepository implements FashionExternalSelectionRepository {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final FashionUserScopeResolver scopes;

    public JdbcFashionExternalSelectionRepository(
            JdbcTemplate jdbc,
            TransactionTemplate transactions,
            FashionUserScopeResolver scopes
    ) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.scopes = scopes;
    }

    @Override
    public void saveAnchor(String externalUserId, Anchor anchor) {
        FashionUserScope scope = scopes.resolve(externalUserId);
        Instant now = Instant.now();
        Instant expiry = anchor.expiresAt() == null ? now.plusSeconds(1800) : anchor.expiresAt();
        transactions.executeWithoutResult(status -> {
            jdbc.update("""
                    UPDATE fashion_external_selection_contexts
                    SET state = 'CANCELLED', updated_at = CURRENT_TIMESTAMP(6)
                    WHERE app_user_id = ? AND state = 'ANCHOR_SELECTED'
                    """, scope.appUserId());
            jdbc.update("""
                    INSERT INTO fashion_external_selection_contexts(
                        id, app_user_id, instance_id, source_scope, state,
                        anchor_candidate_code, anchor_look_reference_code, anchor_look_id,
                        anchor_source_item_index, anchor_image_sha256, anchor_image_asset_id,
                        anchor_image_asset_version, selected_at, expires_at)
                    VALUES (?, ?, ?, 'EXTERNAL_CANDIDATE', 'ANCHOR_SELECTED', ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, UUID.randomUUID().toString(), scope.appUserId(), scope.instanceId(),
                    text(anchor.candidateCode(), 128), text(anchor.lookReferenceCode(), 128), anchor.lookId(),
                    anchor.sourceItemIndex(), text(anchor.imageSha256(), 64), text(anchor.imageAssetId(), 128),
                    Math.max(0, anchor.imageAssetVersion()),
                    Timestamp.from(anchor.selectedAt() == null ? now : anchor.selectedAt()),
                    Timestamp.from(expiry));
        });
    }

    @Override
    public java.util.Optional<Anchor> latestAnchor(String externalUserId) {
        FashionUserScope scope = scopes.resolve(externalUserId);
        return jdbc.query("""
                SELECT anchor_candidate_code, anchor_look_reference_code, anchor_look_id,
                    anchor_source_item_index, anchor_image_sha256, anchor_image_asset_id,
                    anchor_image_asset_version, selected_at, expires_at
                FROM fashion_external_selection_contexts
                WHERE app_user_id = ? AND source_scope = 'EXTERNAL_CANDIDATE'
                    AND state = 'ANCHOR_SELECTED' AND expires_at > CURRENT_TIMESTAMP(6)
                ORDER BY updated_at DESC, id DESC LIMIT 1
                """, (rs, row) -> new Anchor(
                rs.getString("anchor_candidate_code"), rs.getString("anchor_look_reference_code"),
                rs.getLong("anchor_look_id"), rs.getInt("anchor_source_item_index"),
                rs.getString("anchor_image_sha256"), rs.getString("anchor_image_asset_id"),
                rs.getInt("anchor_image_asset_version"), rs.getTimestamp("selected_at").toInstant(),
                rs.getTimestamp("expires_at").toInstant()), scope.appUserId()).stream().findFirst();
    }

    @Override
    public void clear(String externalUserId) {
        FashionUserScope scope = scopes.resolve(externalUserId);
        jdbc.update("""
                UPDATE fashion_external_selection_contexts
                SET state = 'CANCELLED', updated_at = CURRENT_TIMESTAMP(6)
                WHERE app_user_id = ? AND state = 'ANCHOR_SELECTED'
                """, scope.appUserId());
    }

    private static String text(String value, int max) {
        if (value == null) return "";
        String cleaned = value.replace('\u0000', ' ').strip();
        return cleaned.length() <= max ? cleaned : cleaned.substring(0, max);
    }
}
