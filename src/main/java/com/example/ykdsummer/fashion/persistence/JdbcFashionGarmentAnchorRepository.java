package com.example.ykdsummer.fashion.persistence;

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

@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcFashionGarmentAnchorRepository implements FashionGarmentAnchorRepository {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final FashionUserScopeResolver scopes;

    public JdbcFashionGarmentAnchorRepository(
            JdbcTemplate jdbc, TransactionTemplate transactions, FashionUserScopeResolver scopes
    ) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.scopes = scopes;
    }

    @Override
    public void save(String externalUserId, Anchor anchor) {
        FashionUserScope scope = scopes.resolve(externalUserId);
        Instant now = Instant.now();
        Instant expiry = anchor.expiresAt() == null ? now.plusSeconds(1800) : anchor.expiresAt();
        transactions.executeWithoutResult(status -> {
            jdbc.update("""
                    UPDATE fashion_garment_anchors
                    SET state = 'CANCELLED', updated_at = CURRENT_TIMESTAMP(6)
                    WHERE app_user_id = ? AND state = 'SELECTED'
                    """, scope.appUserId());
            jdbc.update("""
                    INSERT INTO fashion_garment_anchors(
                        id, app_user_id, instance_id, source_scope, state, wardrobe_item_id,
                        candidate_code, display_name, garment_role, category_code, color_primary,
                        asset_owner, asset_id, asset_version, image_sha256, selected_at, expires_at)
                    VALUES (?, ?, ?, ?, 'SELECTED', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, UUID.randomUUID().toString(), scope.appUserId(), scope.instanceId(),
                    text(anchor.sourceScope(), 32), anchor.wardrobeItemId() > 0 ? anchor.wardrobeItemId() : null,
                    text(anchor.candidateCode(), 128), text(anchor.displayName(), 255), text(anchor.role(), 32),
                    text(anchor.categoryCode(), 64), text(anchor.colorPrimary(), 64),
                    text(anchor.assetOwner(), 255), text(anchor.assetId(), 128), Math.max(0, anchor.assetVersion()),
                    text(anchor.imageSha256(), 64), Timestamp.from(anchor.selectedAt() == null ? now : anchor.selectedAt()),
                    Timestamp.from(expiry));
        });
    }

    @Override
    public Optional<Anchor> latest(String externalUserId) {
        FashionUserScope scope = scopes.resolve(externalUserId);
        return jdbc.query("""
                SELECT source_scope, wardrobe_item_id, candidate_code, display_name, garment_role,
                    category_code, color_primary, asset_owner, asset_id, asset_version,
                    image_sha256, selected_at, expires_at
                FROM fashion_garment_anchors
                WHERE app_user_id = ? AND state = 'SELECTED' AND expires_at > CURRENT_TIMESTAMP(6)
                ORDER BY updated_at DESC, id DESC LIMIT 1
                """, (rs, row) -> new Anchor(
                rs.getString("source_scope"), rs.getLong("wardrobe_item_id"), rs.getString("candidate_code"),
                rs.getString("display_name"), rs.getString("garment_role"), rs.getString("category_code"),
                rs.getString("color_primary"), rs.getString("asset_owner"), rs.getString("asset_id"),
                rs.getInt("asset_version"), rs.getString("image_sha256"), rs.getTimestamp("selected_at").toInstant(),
                rs.getTimestamp("expires_at").toInstant()), scope.appUserId()).stream().findFirst();
    }

    @Override
    public void clear(String externalUserId) {
        FashionUserScope scope = scopes.resolve(externalUserId);
        jdbc.update("""
                UPDATE fashion_garment_anchors
                SET state = 'CANCELLED', updated_at = CURRENT_TIMESTAMP(6)
                WHERE app_user_id = ? AND state = 'SELECTED'
                """, scope.appUserId());
    }

    private static String text(String value, int max) {
        String cleaned = value == null ? "" : value.replace('\u0000', ' ').strip();
        return cleaned.length() <= max ? cleaned : cleaned.substring(0, max);
    }
}
