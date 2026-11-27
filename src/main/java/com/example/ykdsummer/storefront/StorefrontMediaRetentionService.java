package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Removes expired Storefront media and its transcript after the configured retention window. */
@Component
@ConditionalOnProperty(prefix = "app.storefront", name = {"enabled", "retention-enabled"}, havingValue = "true")
public class StorefrontMediaRetentionService {
    private static final Logger log = LoggerFactory.getLogger(StorefrontMediaRetentionService.class);
    private static final int JOURNEY_BATCH_SIZE = 50;

    private final JdbcTemplate jdbc;
    private final LocalImageAssetStore assets;
    private final StorefrontProperties properties;

    public StorefrontMediaRetentionService(JdbcTemplate jdbc, LocalImageAssetStore assets,
                                           StorefrontProperties properties) {
        this.jdbc = jdbc;
        this.assets = assets;
        this.properties = properties;
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 3_600_000)
    public void purgeExpiredJourneys() {
        Instant cutoff = Instant.now().minus(properties.getMediaRetention());
        List<String> journeyIds = jdbc.query("""
                SELECT j.id
                  FROM storefront_journeys j
                 WHERE j.media_purged_at IS NULL
                   AND COALESCE(j.ended_at, j.expires_at) <= ?
                   AND NOT EXISTS (
                       SELECT 1 FROM storefront_web_request r
                        WHERE r.journey_id = j.id AND r.status IN ('QUEUED', 'RUNNING')
                   )
                   AND NOT EXISTS (
                       SELECT 1 FROM storefront_photo_drafts d
                        WHERE d.journey_id = j.id AND d.state IN ('WAITING', 'RUNNING')
                   )
                 ORDER BY COALESCE(j.ended_at, j.expires_at), j.id
                 LIMIT ?
                """, (rs, row) -> rs.getString(1), Timestamp.from(cutoff), JOURNEY_BATCH_SIZE);
        int purged = 0;
        for (String journeyId : journeyIds) {
            try {
                purgeJourney(journeyId);
                purged++;
            } catch (RuntimeException failure) {
                log.warn("Storefront retention cleanup failed, journey={}, cause={}", journeyId,
                        failure.getClass().getSimpleName());
            }
        }
        if (purged > 0) log.info("Storefront media retention cleanup completed, journeys={}", purged);
    }

    private void purgeJourney(String journeyId) {
        String owner = "storefront-timeline:" + journeyId;
        // Repeatedly take the newest bounded page so journeys with many turns are also fully erased.
        for (int page = 0; page < 32; page++) {
            List<StoredImage> images = assets.recent(owner, 500);
            if (images.isEmpty()) break;
            for (StoredImage image : images) {
                for (int version = image.version(); version >= 1; version--) {
                    if (!assets.deleteVersion(owner, image.assetId(), version)) {
                        throw new IllegalStateException("Storefront media version could not be deleted");
                    }
                }
            }
        }
        if (!assets.recent(owner, 1).isEmpty()) {
            throw new IllegalStateException("Storefront media cleanup exceeded its bounded page limit");
        }

        // Keep a minimal Journey audit row; remove customer text, queued payloads and image references.
        if(plans!=null)plans.purgeJourney(journeyId);
        jdbc.update("DELETE FROM fashion_photo_recognitions WHERE journey_id = ?", journeyId);
        jdbc.update("DELETE FROM storefront_photo_drafts WHERE journey_id = ?", journeyId);
        jdbc.update("DELETE FROM storefront_web_timeline WHERE journey_id = ?", journeyId);
        jdbc.update("DELETE FROM storefront_web_request WHERE journey_id = ?", journeyId);
        jdbc.update("DELETE FROM storefront_journey_consents WHERE journey_id = ?", journeyId);
        jdbc.update("UPDATE storefront_journeys SET media_purged_at = CURRENT_TIMESTAMP(6) "
                + "WHERE id = ? AND media_purged_at IS NULL", journeyId);
    }
    private com.example.ykdsummer.ai.orchestration.AgentPlanStore plans;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setPlans(com.example.ykdsummer.ai.orchestration.AgentPlanStore value){plans=value;}
}
