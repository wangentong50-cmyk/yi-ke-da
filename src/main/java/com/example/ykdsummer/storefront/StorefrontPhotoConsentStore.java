package com.example.ykdsummer.storefront;

import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Durable, Journey-scoped record of the exact photo-processing notice the guest accepted. */
@Component
@ConditionalOnProperty(prefix = "app.storefront", name = "enabled", havingValue = "true")
public class StorefrontPhotoConsentStore {
    public static final String CONSENT_TYPE = "AI_PHOTO_PROCESSING";

    private final JdbcTemplate jdbc;

    public StorefrontPhotoConsentStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public boolean isGranted(String journeyId, String version) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM storefront_journey_consents
                 WHERE journey_id = ? AND consent_type = ? AND consent_version = ?
                   AND granted = TRUE AND revoked_at IS NULL
                """, Integer.class, journeyId, CONSENT_TYPE, version);
        return count != null && count > 0;
    }

    public void grant(String journeyId, String version, String notice, Instant now) {
        jdbc.update("""
                INSERT INTO storefront_journey_consents
                  (journey_id, consent_type, consent_version, granted, granted_at, revoked_at,
                   notice_snapshot, source, created_at)
                VALUES (?, ?, ?, TRUE, ?, NULL, ?, 'STOREFRONT', ?)
                ON DUPLICATE KEY UPDATE granted = TRUE, granted_at = VALUES(granted_at),
                    revoked_at = NULL, notice_snapshot = VALUES(notice_snapshot), source = 'STOREFRONT'
                """, journeyId, CONSENT_TYPE, version, Timestamp.from(now), notice, Timestamp.from(now));
    }

    public void revoke(String journeyId, String version, Instant now) {
        jdbc.update("""
                UPDATE storefront_journey_consents
                   SET granted = FALSE, revoked_at = ?
                 WHERE journey_id = ? AND consent_type = ? AND consent_version = ?
                """, Timestamp.from(now), journeyId, CONSENT_TYPE, version);
    }

    public record ConsentView(String consentVersion, String notice, boolean granted) { }
}
