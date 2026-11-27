package com.example.ykdsummer.storefront;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** The current on-site photo belongs to one journey, even for a member with other saved templates. */
@Component
@ConditionalOnProperty(prefix = "app.storefront", name = "enabled", havingValue = "true")
public class StorefrontPersonPhotoStore {
    private final JdbcTemplate jdbc;
    public StorefrontPersonPhotoStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public void save(Photo photo) {
        jdbc.update("""
                INSERT INTO storefront_current_person_photo
                  (journey_id, scoped_user_id, request_id, timeline_asset_id, timeline_asset_version,
                   content_hash, person_template_id, quality_status, guidance, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE scoped_user_id=VALUES(scoped_user_id), request_id=VALUES(request_id),
                    timeline_asset_id=VALUES(timeline_asset_id), timeline_asset_version=VALUES(timeline_asset_version),
                    content_hash=VALUES(content_hash), person_template_id=VALUES(person_template_id),
                    quality_status=VALUES(quality_status), guidance=VALUES(guidance), expires_at=VALUES(expires_at),
                    updated_at=CURRENT_TIMESTAMP(6)
                """, photo.journeyId(), photo.userId(), photo.requestId(), photo.assetId(), photo.version(),
                photo.contentHash(), photo.templateId(), photo.status(), photo.guidance(), Timestamp.from(photo.expiresAt()));
    }

    public Optional<Photo> current(String journeyId, String userId) {
        Timestamp now = Timestamp.from(Instant.now());
        return jdbc.query("""
                SELECT p.* FROM storefront_current_person_photo p JOIN storefront_journeys j ON j.id=p.journey_id
                 WHERE p.journey_id=? AND p.scoped_user_id=? AND j.scoped_user_id=?
                   AND j.ended_at IS NULL AND j.expires_at>? AND p.expires_at>?
                """, (rs, row) -> new Photo(rs.getString("journey_id"), rs.getString("scoped_user_id"),
                rs.getString("request_id"), rs.getString("timeline_asset_id"), rs.getInt("timeline_asset_version"),
                rs.getString("content_hash"), rs.getString("person_template_id"), rs.getString("quality_status"),
                rs.getString("guidance"), rs.getTimestamp("expires_at").toInstant()), journeyId, userId, userId, now, now)
                .stream().findFirst();
    }

    public record Photo(String journeyId, String userId, String requestId, String assetId, int version,
                        String contentHash, String templateId, String status, String guidance, Instant expiresAt) {
        public boolean ready() { return "READY".equals(status) && templateId != null && !templateId.isBlank(); }
        public String photoId() { return assetId + ":v" + version; }
    }
}
