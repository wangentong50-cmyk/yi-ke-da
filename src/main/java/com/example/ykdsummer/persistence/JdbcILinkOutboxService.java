package com.example.ykdsummer.persistence;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.bot.file.LocalDocumentAssetStore;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.bot.runtime.ILinkContextTokenPolicy;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Persists reply parts and attachment references before any platform send is attempted. */
@Service
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcILinkOutboxService {
    private static final Duration PART_LEASE = Duration.ofMinutes(10);
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final LocalImageAssetStore images;
    private final LocalDocumentAssetStore documents;
    private final ILinkContextTokenPolicy contextTokens;

    @Autowired
    public JdbcILinkOutboxService(JdbcTemplate jdbc, TransactionTemplate transactions,
            LocalImageAssetStore images, LocalDocumentAssetStore documents,
            ILinkContextTokenPolicy contextTokens) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.images = images;
        this.documents = documents;
        this.contextTokens = contextTokens;
    }

    public JdbcILinkOutboxService(JdbcTemplate jdbc, TransactionTemplate transactions,
            LocalImageAssetStore images, LocalDocumentAssetStore documents) {
        this(jdbc, transactions, images, documents, new ILinkContextTokenPolicy(Duration.ofHours(1)));
    }

    public boolean hasParts(long inboxId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM ilink_outbox_parts WHERE inbox_id = ?",
                Integer.class, inboxId);
        return count != null && count > 0;
    }

    /** Stores all text and attachments as independent rows; binaries live in the configured asset stores. */
    public void persistReply(long inboxId, String scopedUserId, ILinkReply reply) {
        persistReply(inboxId, scopedUserId, reply, Instant.now());
    }

    public void persistReply(long inboxId, String scopedUserId, ILinkReply reply, Instant contextObservedAt) {
        String persistedOwner = jdbc.queryForObject("SELECT scoped_user_id FROM ilink_inbox WHERE id = ?",
                String.class, inboxId);
        if (!java.util.Objects.equals(persistedOwner, scopedUserId)) {
            throw new SecurityException("Outbox owner does not match its inbox row");
        }
        if (hasParts(inboxId)) return;
        List<NewPart> parts = new ArrayList<>();
        if (reply instanceof ILinkReply.Text text) {
            addText(parts, text.value());
        } else if (reply instanceof ILinkReply.Image image) {
            addImage(parts, inboxId, image.bytes());
            addText(parts, image.followUpText());
        } else if (reply instanceof ILinkReply.ImageBatch batch) {
            String lead = textBeforeImages(batch.followUpText());
            addText(parts, lead);
            for (byte[] bytes : batch.images()) addImage(parts, inboxId, bytes);
            if (!batch.images().isEmpty()) parts.add(new NewPart("IMAGE_FAILURE_NOTICE", ""));
        } else if (reply instanceof ILinkReply.AudioFile audio) {
            addFile(parts, inboxId, "AUDIO", audio.fileName(), audio.bytes());
        } else if (reply instanceof ILinkReply.DocumentFile document) {
            addFile(parts, inboxId, "FILE", document.fileName(), document.bytes());
            addText(parts, document.followUpText());
        }
        if (parts.isEmpty()) return;
        Instant observedAt = contextObservedAt == null ? Instant.now() : contextObservedAt;
        transactions.executeWithoutResult(status -> {
            for (int ordinal = 0; ordinal < parts.size(); ordinal++) {
                NewPart part = parts.get(ordinal);
                jdbc.update("""
                        INSERT INTO ilink_outbox_parts(part_id, inbox_id, ordinal_number, part_type, text_content,
                            asset_id, asset_version, context_token_observed_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """, "inbox-" + inboxId + "-" + (ordinal + 1), inboxId, ordinal + 1,
                        part.type(), part.content(), part.assetId(), part.assetVersion(), Timestamp.from(observedAt));
            }
        });
    }

    public boolean hasPending(long inboxId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM ilink_outbox_parts
                WHERE inbox_id = ? AND status IN ('PENDING', 'SENDING')
                """, Integer.class, inboxId);
        return count != null && count > 0;
    }

    public boolean hasFailedImage(long inboxId) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM ilink_outbox_parts
                WHERE inbox_id = ? AND part_type = 'IMAGE' AND status = 'FAILED'
                """, Integer.class, inboxId);
        return count != null && count > 0;
    }

    public Optional<Part> claimNext(long inboxId, String workerId, Instant now) {
        return claimNext(inboxId, workerId, now, true);
    }

    /** The durable sender supplies whether this original message still has a usable platform token. */
    public Optional<Part> claimNext(long inboxId, String workerId, Instant now, String contextToken) {
        return claimNext(inboxId, workerId, now, contextToken != null && !contextToken.isBlank());
    }

    private Optional<Part> claimNext(long inboxId, String workerId, Instant now, boolean tokenPresent) {
        return transactions.execute(status -> {
            Instant observedBefore = now.minus(contextTokens.maximumAge());
            Instant futureAfter = now.plus(Duration.ofMinutes(5));
            jdbc.update("""
                    UPDATE ilink_outbox_parts SET status = 'FAILED', lease_owner = NULL, lease_until = NULL,
                        failure_code = 'CONTEXT_EXPIRED'
                    WHERE inbox_id = ? AND status = 'PENDING'
                      AND (context_token_observed_at IS NULL OR context_token_observed_at < ?
                           OR context_token_observed_at > ?)
                    """, inboxId, Timestamp.from(observedBefore), Timestamp.from(futureAfter));
            if (!tokenPresent) {
                jdbc.update("""
                        UPDATE ilink_outbox_parts SET status = 'FAILED', lease_owner = NULL, lease_until = NULL,
                            failure_code = 'CONTEXT_MISSING'
                        WHERE inbox_id = ? AND status = 'PENDING'
                        """, inboxId);
            }
            jdbc.update("""
                    UPDATE ilink_outbox_parts SET status = 'UNKNOWN', lease_owner = NULL, lease_until = NULL,
                        failure_code = 'LEASE_EXPIRED'
                    WHERE inbox_id = ? AND status = 'SENDING' AND lease_until < ?
                    """, inboxId, Timestamp.from(now));
            jdbc.update("""
                    UPDATE ilink_send_attempts a
                    JOIN ilink_outbox_parts p ON p.part_id = a.part_id AND p.attempts = a.attempt_number
                    SET a.status = 'UNKNOWN', a.failure_code = 'LEASE_EXPIRED', a.finished_at = CURRENT_TIMESTAMP
                    WHERE p.inbox_id = ? AND p.status = 'UNKNOWN' AND a.status = 'SENDING'
                    """, inboxId);
            List<Part> due = jdbc.query("""
                    SELECT part_id, inbox_id, ordinal_number, part_type, text_content, asset_id,
                        asset_version, attempts, status
                    FROM ilink_outbox_parts
                    WHERE inbox_id = ? AND status = 'PENDING' AND next_attempt_at <= ?
                    ORDER BY ordinal_number LIMIT 1 FOR UPDATE SKIP LOCKED
                    """, (rs, row) -> map(rs), inboxId, Timestamp.from(now));
            if (due.isEmpty()) return Optional.empty();
            Part selected = due.getFirst();
            int attempt = selected.attempts() + 1;
            jdbc.update("""
                    UPDATE ilink_outbox_parts SET status = 'SENDING', attempts = ?, lease_owner = ?, lease_until = ?
                    WHERE part_id = ? AND status = 'PENDING'
                    """, attempt, workerId, Timestamp.from(now.plus(PART_LEASE)), selected.partId());
            jdbc.update("""
                    INSERT INTO ilink_send_attempts(part_id, attempt_number, status)
                    VALUES (?, ?, 'SENDING')
                    """, selected.partId(), attempt);
            return Optional.of(new Part(selected.partId(), selected.inboxId(), selected.ordinal(), selected.type(),
                    selected.content(), selected.assetId(), selected.assetVersion(), attempt, "SENDING"));
        });
    }

    public boolean finish(Part part, String workerId, String outcome, String failureCode) {
        if (!List.of("PLATFORM_ACCEPTED", "UNKNOWN", "FAILED", "SKIPPED").contains(outcome)) {
            throw new IllegalArgumentException("Invalid outbox outcome");
        }
        Boolean completed = transactions.execute(status -> {
            int updated = jdbc.update("""
                    UPDATE ilink_outbox_parts SET status = ?, lease_owner = NULL, lease_until = NULL,
                        platform_accepted_at = CASE WHEN ? = 'PLATFORM_ACCEPTED' THEN CURRENT_TIMESTAMP ELSE NULL END,
                        failure_code = ?
                    WHERE part_id = ? AND status = 'SENDING' AND lease_owner = ?
                    """, outcome, outcome, failureCode, part.partId(), workerId);
            if (updated != 1) return false;
            jdbc.update("""
                    UPDATE ilink_send_attempts SET status = ?, failure_code = ?, finished_at = CURRENT_TIMESTAMP
                    WHERE part_id = ? AND attempt_number = ? AND status = 'SENDING'
                    """, outcome, failureCode, part.partId(), part.attempts());
            return true;
        });
        return Boolean.TRUE.equals(completed);
    }

    public String finalStatus(long inboxId) {
        List<String> statuses = jdbc.query("SELECT status FROM ilink_outbox_parts WHERE inbox_id = ? ORDER BY ordinal_number",
                (rs, row) -> rs.getString(1), inboxId);
        if (statuses.isEmpty()) return "ACCEPTED";
        if (statuses.stream().anyMatch(value -> value.equals("PENDING") || value.equals("SENDING"))) {
            return "READY_TO_SEND";
        }
        if (statuses.contains("UNKNOWN")) return "UNKNOWN";
        if (statuses.contains("FAILED")) return "FAILED";
        return "ACCEPTED";
    }

    public byte[] readAttachment(Part part, String scopedUserId) {
        String persistedOwner = jdbc.queryForObject("SELECT scoped_user_id FROM ilink_inbox WHERE id = ?",
                String.class, part.inboxId());
        if (!java.util.Objects.equals(persistedOwner, scopedUserId)) {
            throw new SecurityException("Outbox attachment owner does not match its inbox row");
        }
        if (part.assetId() == null || part.assetVersion() == null) {
            throw new IllegalStateException("Outbox attachment has no asset reference");
        }
        if (part.type().equals("IMAGE")) {
            var stored = images.find(outboxOwner(part.inboxId()), part.assetId(), part.assetVersion())
                    .orElseThrow(() -> new IllegalStateException("Outbox image asset is missing"));
            return images.readBytes(stored);
        }
        var stored = documents.find(outboxOwner(part.inboxId()), part.assetId(), part.assetVersion())
                .orElseThrow(() -> new IllegalStateException("Outbox document asset is missing"));
        return documents.readBytes(stored);
    }

    private void addImage(List<NewPart> parts, long inboxId, byte[] bytes) {
        if (bytes == null || bytes.length == 0) throw new IllegalArgumentException("Reply image is empty");
        var stored = images.saveGenerated(outboxOwner(inboxId), "ilink-outbox:" + inboxId, bytes, null);
        parts.add(new NewPart("IMAGE", null, stored.assetId(), stored.version()));
    }

    private void addFile(List<NewPart> parts, long inboxId, String type, String fileName, byte[] bytes) {
        if (bytes == null || bytes.length == 0) throw new IllegalArgumentException("Reply file is empty");
        String safeName = fileName == null || fileName.isBlank() ? "reply.bin" : fileName;
        String format = extension(safeName);
        var stored = documents.create(outboxOwner(inboxId), safeName,
                format, bytes, "Durable iLink reply attachment");
        parts.add(new NewPart(type, stored.fileName(), stored.assetId(), stored.version()));
    }

    private static void addText(List<NewPart> parts, String text) {
        if (text != null && !text.isBlank()) parts.add(new NewPart("TEXT", text.strip()));
    }

    private static String textBeforeImages(String value) {
        if (value == null) return "";
        return value.strip().replace("已经一起发给你", "将随后发给你").replace("已一起发给你", "将随后发给你");
    }

    private static String extension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) return "bin";
        return fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String outboxOwner(long inboxId) { return "ilink-outbox:" + inboxId; }

    private static Part map(ResultSet rs) throws SQLException {
        return new Part(rs.getString("part_id"), rs.getLong("inbox_id"), rs.getInt("ordinal_number"),
                rs.getString("part_type"), rs.getString("text_content"), rs.getString("asset_id"),
                (Integer) rs.getObject("asset_version"), rs.getInt("attempts"), rs.getString("status"));
    }

    public record Part(String partId, long inboxId, int ordinal, String type, String content,
            String assetId, Integer assetVersion, int attempts, String status) { }

    private record NewPart(String type, String content, String assetId, Integer assetVersion) {
        private NewPart(String type, String content) { this(type, content, null, null); }
        private NewPart(String type, String content, String assetId, int assetVersion) {
            this(type, content, assetId, Integer.valueOf(assetVersion));
        }
    }
}
