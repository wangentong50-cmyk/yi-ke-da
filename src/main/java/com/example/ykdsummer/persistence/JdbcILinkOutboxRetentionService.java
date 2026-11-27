package com.example.ykdsummer.persistence;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.bot.file.LocalDocumentAssetStore;
import java.time.Duration;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Deletes old private outbox binaries while retaining message, part, and send-attempt audit rows. */
@Component
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcILinkOutboxRetentionService {
    private static final Logger log = LoggerFactory.getLogger(JdbcILinkOutboxRetentionService.class);

    private final JdbcTemplate jdbc;
    private final LocalImageAssetStore images;
    private final LocalDocumentAssetStore documents;
    private final Duration retention;
    private volatile ImageAssetMetadataStore imageMetadata = ImageAssetMetadataStore.disabled();
    private volatile DocumentAssetMetadataStore documentMetadata = DocumentAssetMetadataStore.disabled();

    public JdbcILinkOutboxRetentionService(JdbcTemplate jdbc, LocalImageAssetStore images,
            LocalDocumentAssetStore documents,
            @Value("${app.ilink.outbox.binary-retention:30d}") Duration retention) {
        this.jdbc = jdbc;
        this.images = images;
        this.documents = documents;
        this.retention = retention == null || retention.isNegative() || retention.isZero()
                ? Duration.ofDays(30) : retention;
    }

    @Autowired(required = false)
    void setImageMetadata(ImageAssetMetadataStore imageMetadata) {
        this.imageMetadata = imageMetadata == null ? ImageAssetMetadataStore.disabled() : imageMetadata;
    }

    @Autowired(required = false)
    void setDocumentMetadata(DocumentAssetMetadataStore documentMetadata) {
        this.documentMetadata = documentMetadata == null
                ? DocumentAssetMetadataStore.disabled() : documentMetadata;
    }

    @Scheduled(fixedDelayString = "${app.ilink.outbox.cleanup-interval:6h}",
            initialDelayString = "${app.ilink.outbox.cleanup-initial-delay:5m}")
    public void cleanupExpired() {
        cleanupExpired(Instant.now(), 200);
    }

    public int cleanupExpired(Instant now, int limit) {
        if (now == null) throw new IllegalArgumentException("cleanup time is required");
        List<Attachment> candidates = jdbc.query("""
                SELECT p.part_id, p.inbox_id, p.part_type, p.asset_id, p.asset_version,
                    i.scoped_user_id
                FROM ilink_outbox_parts p
                JOIN ilink_inbox i ON i.id = p.inbox_id
                WHERE p.binary_deleted_at IS NULL
                  AND p.created_at <= ?
                  AND p.status IN ('PLATFORM_ACCEPTED', 'SKIPPED')
                  AND i.status = 'ACCEPTED'
                  AND p.asset_id IS NOT NULL AND p.asset_version IS NOT NULL
                  AND p.part_type IN ('IMAGE', 'AUDIO', 'FILE')
                ORDER BY p.created_at
                LIMIT ?
                """, (rs, row) -> new Attachment(rs.getString("part_id"), rs.getLong("inbox_id"),
                rs.getString("part_type"), rs.getString("asset_id"), rs.getInt("asset_version"),
                rs.getString("scoped_user_id")), Timestamp.from(now.minus(retention)), Math.max(1, Math.min(limit, 1000)));
        int deleted = 0;
        for (Attachment attachment : candidates) {
            try {
                deleteBinary(attachment);
                deleted += jdbc.update("""
                        UPDATE ilink_outbox_parts SET binary_deleted_at = CURRENT_TIMESTAMP
                        WHERE part_id = ? AND binary_deleted_at IS NULL
                          AND status IN ('PLATFORM_ACCEPTED', 'SKIPPED')
                        """, attachment.partId());
            } catch (RuntimeException failure) {
                log.warn("Could not remove expired durable iLink attachment, partId={}, reason={}",
                        attachment.partId(), failure.getClass().getSimpleName());
            }
        }
        if (deleted > 0) log.info("Removed expired durable iLink reply binaries, count={}", deleted);
        return deleted;
    }

    private void deleteBinary(Attachment attachment) {
        String owner = "ilink-outbox:" + attachment.inboxId();
        if (attachment.type().equals("IMAGE")) {
            if (!images.deleteVersion(owner, attachment.assetId(), attachment.assetVersion())) {
                throw new IllegalStateException("Outbox image version could not be deleted");
            }
            if (!imageMetadata.deleteUnreferencedVersion(owner, attachment.assetId(), attachment.assetVersion())) {
                throw new IllegalStateException("Outbox image metadata is still referenced");
            }
        } else {
            if (!documents.deleteVersion(owner, attachment.assetId(), attachment.assetVersion())) {
                throw new IllegalStateException("Outbox document version could not be deleted");
            }
            if (!documentMetadata.deleteVersion(owner, attachment.assetId(), attachment.assetVersion())) {
                throw new IllegalStateException("Outbox document metadata is still referenced");
            }
        }
    }

    private record Attachment(String partId, long inboxId, String type, String assetId, int assetVersion,
            String scopedUserId) { }
}
