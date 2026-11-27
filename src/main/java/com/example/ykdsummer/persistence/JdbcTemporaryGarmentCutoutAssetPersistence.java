package com.example.ykdsummer.persistence;

import com.example.ykdsummer.fashion.application.TemporaryGarmentCutoutAssetPersistence;
import com.example.ykdsummer.fashion.identity.FashionUserScope;
import com.example.ykdsummer.fashion.identity.FashionUserScopeResolver;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcTemporaryGarmentCutoutAssetPersistence implements TemporaryGarmentCutoutAssetPersistence {
    private final JdbcTemplate jdbc;
    private final FashionUserScopeResolver scopes;

    public JdbcTemporaryGarmentCutoutAssetPersistence(JdbcTemplate jdbc, FashionUserScopeResolver scopes) {
        this.jdbc = jdbc;
        this.scopes = scopes;
    }

    @Override
    public Optional<Asset> find(String userId, String referenceId, String sourceAssetId,
                                int sourceVersion, String sourceHash, Instant now) {
        FashionUserScope scope = scopes.resolve(userId);
        return jdbc.query("""
                SELECT id, reference_id, source_asset_id, source_asset_version, source_sha256,
                       result_owner_id, result_asset_id, result_asset_version, expires_at, appearance_policy
                FROM temporary_garment_cutout_assets
                WHERE app_user_id = ? AND reference_id = ? AND source_asset_id = ?
                  AND source_asset_version = ? AND source_sha256 = ? AND expires_at > ?
                """, (rs, index) -> new Asset(rs.getLong("id"), rs.getString("reference_id"),
                rs.getString("source_asset_id"), rs.getInt("source_asset_version"),
                rs.getString("source_sha256"), rs.getString("result_owner_id"),
                rs.getString("result_asset_id"), rs.getInt("result_asset_version"),
                rs.getTimestamp("expires_at").toInstant(), rs.getString("appearance_policy")), scope.appUserId(), referenceId,
                sourceAssetId, sourceVersion, sourceHash, Timestamp.from(now)).stream().findFirst();
    }

    @Override
    public void save(String userId, Asset asset) {
        FashionUserScope scope = scopes.resolve(userId);
        jdbc.update("""
                INSERT INTO temporary_garment_cutout_assets(
                    app_user_id, instance_id, reference_id, source_asset_id, source_asset_version,
                    source_sha256, result_owner_id, result_asset_id, result_asset_version, expires_at, appearance_policy)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE source_asset_id = VALUES(source_asset_id),
                    source_asset_version = VALUES(source_asset_version), source_sha256 = VALUES(source_sha256),
                    result_owner_id = VALUES(result_owner_id), result_asset_id = VALUES(result_asset_id),
                    result_asset_version = VALUES(result_asset_version), expires_at = VALUES(expires_at),
                    appearance_policy = VALUES(appearance_policy)
                """, scope.appUserId(), scope.instanceId(), asset.referenceId(), asset.sourceAssetId(),
                asset.sourceVersion(), asset.sourceHash(), asset.ownerId(), asset.resultAssetId(),
                asset.resultVersion(), Timestamp.from(asset.expiresAt()), asset.appearancePolicy());
    }

    @Override
    public List<Asset> expired(Instant now, int limit) {
        return jdbc.query("""
                SELECT id, reference_id, source_asset_id, source_asset_version, source_sha256,
                       result_owner_id, result_asset_id, result_asset_version, expires_at, appearance_policy
                FROM temporary_garment_cutout_assets WHERE expires_at <= ? ORDER BY expires_at LIMIT ?
                """, (rs, index) -> new Asset(rs.getLong("id"), rs.getString("reference_id"),
                rs.getString("source_asset_id"), rs.getInt("source_asset_version"),
                rs.getString("source_sha256"), rs.getString("result_owner_id"),
                rs.getString("result_asset_id"), rs.getInt("result_asset_version"),
                rs.getTimestamp("expires_at").toInstant(), rs.getString("appearance_policy")), Timestamp.from(now), Math.max(1, limit));
    }

    @Override
    public void delete(Asset asset) {
        jdbc.update("DELETE FROM temporary_garment_cutout_assets WHERE id = ? AND expires_at <= ?",
                asset.id(), Timestamp.from(Instant.now()));
    }
}
