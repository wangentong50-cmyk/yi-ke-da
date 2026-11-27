package com.example.ykdsummer.persistence;

import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcImageAssetMetadataStore implements ImageAssetMetadataStore {
    private static final Logger log = LoggerFactory.getLogger(JdbcImageAssetMetadataStore.class);
    private final JdbcTemplate jdbc;

    public JdbcImageAssetMetadataStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Override
    public void record(String userId, StoredImage image, String storageProvider) {
        if (userId == null || userId.isBlank() || image == null) return;
        try {
            ManagedInstanceScope scope = ManagedInstanceScope.parse(userId);
            Long platformUserId = scope.resolvePlatformUserId(jdbc);
            jdbc.update("""
                    INSERT INTO asset_versions(external_user_id, platform_user_id, instance_id, asset_id, version, asset_kind, storage_provider,
                        object_key, mime_type, source, prompt, tags, created_at)
                    VALUES (?, ?, ?, ?, ?, 'IMAGE', ?, ?, ?, ?, ?, ?, ?)
                    ON DUPLICATE KEY UPDATE platform_user_id = COALESCE(VALUES(platform_user_id), platform_user_id),
                        instance_id = COALESCE(VALUES(instance_id), instance_id), storage_provider = VALUES(storage_provider), object_key = VALUES(object_key),
                        mime_type = VALUES(mime_type), source = VALUES(source), prompt = VALUES(prompt),
                        tags = VALUES(tags), updated_at = CURRENT_TIMESTAMP
                    """, userId, platformUserId, scope.instanceId(), image.assetId(), image.version(), safe(storageProvider), image.file().toString(),
                    safe(image.mediaType()), safe(image.source()), safe(image.prompt()), safe(image.tags()),
                    java.sql.Timestamp.from(image.createdAt()));
        } catch (RuntimeException exception) {
            log.warn("Could not persist image asset metadata, user={}", Integer.toHexString(userId.hashCode()), exception);
        }
    }

    @Override
    public void markTemporary(String userId, StoredImage image, Instant expiresAt) {
        if (userId == null || userId.isBlank() || image == null || expiresAt == null
                || !"uploaded".equalsIgnoreCase(image.source())) return;
        try {
            jdbc.update("""
                    INSERT INTO temporary_image_buffer_assets(external_user_id, asset_id, version, expires_at)
                    VALUES (?, ?, ?, ?)
                    ON DUPLICATE KEY UPDATE expires_at = GREATEST(expires_at, VALUES(expires_at))
                    """, userId, image.assetId(), image.version(), Timestamp.from(expiresAt));
        } catch (RuntimeException exception) {
            throw new IllegalStateException("Temporary image retention could not be persisted", exception);
        }
    }

    @Override
    public List<TemporaryImage> expiredTemporary(Instant now, int limit) {
        int boundedLimit = Math.max(1, Math.min(limit, 1000));
        return jdbc.query("""
                SELECT external_user_id, asset_id, version, expires_at
                FROM temporary_image_buffer_assets
                WHERE expires_at <= ?
                ORDER BY expires_at
                LIMIT ?
                """, (rs, row) -> new TemporaryImage(rs.getString(1), rs.getString(2), rs.getInt(3),
                rs.getTimestamp(4).toInstant()), Timestamp.from(now), boundedLimit);
    }

    @Override
    public List<TemporaryImage> recentTemporary(String userId, Instant now, int limit) {
        if (userId == null || userId.isBlank() || now == null) return List.of();
        int boundedLimit = Math.max(1, Math.min(limit, 500));
        return jdbc.query("""
                SELECT b.external_user_id, b.asset_id, b.version, b.expires_at
                FROM temporary_image_buffer_assets b
                JOIN asset_versions a
                  ON a.external_user_id = b.external_user_id
                 AND a.asset_id = b.asset_id
                 AND a.version = b.version
                 AND a.asset_kind = 'IMAGE'
                 AND a.source = 'uploaded'
                WHERE b.external_user_id = ? AND b.expires_at > ?
                ORDER BY b.expires_at DESC
                LIMIT ?
                """, (rs, row) -> new TemporaryImage(rs.getString(1), rs.getString(2), rs.getInt(3),
                rs.getTimestamp(4).toInstant()), userId, Timestamp.from(now), boundedLimit);
    }

    @Override
    public boolean deleteUnreferencedVersion(String userId, String assetId, int version) {
        if (userId == null || userId.isBlank() || assetId == null || assetId.isBlank() || version < 1) return false;
        if (hasActiveWork(userId, assetId, version)) return false;
        try {
            jdbc.update("DELETE FROM asset_versions WHERE external_user_id = ? AND asset_id = ? AND version = ?",
                    userId, assetId, version);
            return true;
        } catch (org.springframework.dao.DataIntegrityViolationException referenced) {
            return false;
        }
    }

    @Override
    public boolean hasActiveWork(String userId, String assetId, int version) {
        if (userId == null || userId.isBlank() || assetId == null || assetId.isBlank() || version < 1) return false;
        Integer inUse = jdbc.queryForObject("""
                SELECT COUNT(*) FROM async_tasks
                WHERE external_user_id = ? AND status IN ('RUNNING','UNKNOWN')
                  AND ((task_type = 'REVISION' AND source_asset_id = ?
                        AND (source_version = 0 OR source_version = ?))
                    OR (task_type = 'MULTI_REVISION'
                        AND FIND_IN_SET(?, REPLACE(source_asset_id, '|', ',')) > 0))
                """, Integer.class, userId, assetId, version, assetId);
        return inUse != null && inUse > 0;
    }

    @Override
    public void forgetTemporary(String userId, String assetId, int version) {
        if (userId == null || userId.isBlank() || assetId == null || assetId.isBlank() || version < 1) return;
        jdbc.update("""
                DELETE FROM temporary_image_buffer_assets
                WHERE external_user_id = ? AND asset_id = ? AND version = ?
                """, userId, assetId, version);
    }

    private static String safe(String value) { return value == null ? "" : value; }
}
