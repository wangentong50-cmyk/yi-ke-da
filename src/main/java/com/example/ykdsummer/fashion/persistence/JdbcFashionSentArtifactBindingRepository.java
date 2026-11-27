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

/** JDBC persistence for short-lived sent-image identity bindings. */
@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcFashionSentArtifactBindingRepository implements FashionSentArtifactBindingRepository {

    private final JdbcTemplate jdbc;
    private final FashionUserScopeResolver scopes;

    public JdbcFashionSentArtifactBindingRepository(JdbcTemplate jdbc, FashionUserScopeResolver scopes) {
        this.jdbc = jdbc;
        this.scopes = scopes;
    }

    @Override
    public void save(String externalUserId, FashionSentArtifactBinding binding) {
        FashionUserScope scope = scopes.resolve(externalUserId);
        jdbc.update("""
                INSERT INTO fashion_sent_artifact_bindings(
                    id, app_user_id, instance_id, source_scope, candidate_code,
                    look_reference_code, look_id, source_item_index, image_sha256,
                    image_asset_id, image_asset_version, display_rank, sent_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID().toString(), scope.appUserId(), scope.instanceId(),
                text(binding.sourceScope(), 32), text(binding.candidateCode(), 128),
                text(binding.lookReferenceCode(), 128), binding.lookId(), binding.sourceItemIndex(),
                text(binding.imageSha256(), 64), text(binding.imageAssetId(), 128),
                Math.max(0, binding.imageAssetVersion()), boundedDisplayRank(binding.displayRank()),
                Timestamp.from(binding.sentAt() == null ? Instant.now() : binding.sentAt()),
                Timestamp.from(binding.expiresAt() == null ? Instant.now().plusSeconds(1800) : binding.expiresAt()));
    }

    @Override
    public List<FashionSentArtifactBinding> findRecent(String externalUserId, String imageSha256, Instant now) {
        FashionUserScope scope = scopes.resolve(externalUserId);
        Instant current = now == null ? Instant.now() : now;
        return jdbc.query("""
                SELECT source_scope, candidate_code, look_reference_code, look_id, source_item_index,
                    image_sha256, image_asset_id, image_asset_version, display_rank, sent_at, expires_at
                FROM fashion_sent_artifact_bindings
                WHERE app_user_id = ? AND image_sha256 = ? AND expires_at > ?
                ORDER BY sent_at DESC, display_rank ASC
                LIMIT 20
                """, (rs, row) -> new FashionSentArtifactBinding(
                rs.getString("source_scope"), rs.getString("candidate_code"),
                rs.getString("look_reference_code"), rs.getLong("look_id"),
                rs.getInt("source_item_index"), rs.getString("image_sha256"),
                rs.getString("image_asset_id"), rs.getInt("image_asset_version"),
                rs.getInt("display_rank"), rs.getTimestamp("sent_at").toInstant(),
                rs.getTimestamp("expires_at").toInstant()),
                scope.appUserId(), text(imageSha256, 64), Timestamp.from(current));
    }

    private static String text(String value, int max) {
        if (value == null) return "";
        String cleaned = value.replace('\u0000', ' ').strip();
        return cleaned.length() <= max ? cleaned : cleaned.substring(0, max);
    }

    private static int boundedDisplayRank(int displayRank) {
        return Math.min(255, Math.max(1, displayRank));
    }
}
