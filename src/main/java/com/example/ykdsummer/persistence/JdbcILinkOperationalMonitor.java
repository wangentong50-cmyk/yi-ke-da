package com.example.ykdsummer.persistence;

import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Exposes durable delivery backlog as low-cardinality metrics and logs actionable recovery alerts. */
@Component
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcILinkOperationalMonitor {
    private static final Logger log = LoggerFactory.getLogger(JdbcILinkOperationalMonitor.class);

    private final JdbcTemplate jdbc;
    private final long backlogWarningThreshold;
    private final Duration oldestWarningAge;
    private final AtomicLong inboxBacklog = new AtomicLong();
    private final AtomicLong inboxUnknown = new AtomicLong();
    private final AtomicLong inboxWaitingImage = new AtomicLong();
    private final AtomicLong inboxOldestAgeSeconds = new AtomicLong();
    private final AtomicLong outboxPending = new AtomicLong();
    private final AtomicLong outboxUnknown = new AtomicLong();
    private final AtomicLong outboxFailed = new AtomicLong();
    private final AtomicLong outboxOldestAgeSeconds = new AtomicLong();

    public JdbcILinkOperationalMonitor(
            JdbcTemplate jdbc,
            MeterRegistry meters,
            @Value("${app.ilink.operations.backlog-warning-threshold:25}") long backlogWarningThreshold,
            @Value("${app.ilink.operations.oldest-warning-age:5m}") Duration oldestWarningAge
    ) {
        this.jdbc = jdbc;
        this.backlogWarningThreshold = Math.max(1L, backlogWarningThreshold);
        this.oldestWarningAge = oldestWarningAge == null || oldestWarningAge.isZero() || oldestWarningAge.isNegative()
                ? Duration.ofMinutes(5) : oldestWarningAge;
        meters.gauge("ilink.inbox.backlog", inboxBacklog);
        meters.gauge("ilink.inbox.unknown", inboxUnknown);
        meters.gauge("ilink.inbox.waiting_image", inboxWaitingImage);
        meters.gauge("ilink.inbox.oldest_age_seconds", inboxOldestAgeSeconds);
        meters.gauge("ilink.outbox.pending", outboxPending);
        meters.gauge("ilink.outbox.unknown", outboxUnknown);
        meters.gauge("ilink.outbox.failed", outboxFailed);
        meters.gauge("ilink.outbox.oldest_age_seconds", outboxOldestAgeSeconds);
    }

    @Scheduled(fixedDelayString = "${app.ilink.operations.monitor-interval:30s}",
            initialDelayString = "${app.ilink.operations.monitor-initial-delay:15s}")
    public void observe() {
        Instant now = Instant.now();
        try {
            QueueSnapshot inbox = jdbc.query("""
                    SELECT SUM(status IN ('RECEIVED', 'RUNNING', 'READY_TO_SEND', 'WAITING_IMAGE')) AS backlog,
                        SUM(status = 'UNKNOWN') AS unknown_count,
                        SUM(status = 'WAITING_IMAGE') AS waiting_image,
                        MIN(CASE WHEN status IN ('RECEIVED', 'RUNNING', 'READY_TO_SEND', 'WAITING_IMAGE')
                            THEN received_at ELSE NULL END) AS oldest
                    FROM ilink_inbox
                    """, rs -> {
                rs.next();
                return new QueueSnapshot(rs.getLong("backlog"), rs.getLong("unknown_count"),
                        rs.getLong("waiting_image"), instant(rs.getTimestamp("oldest")));
            });
            QueueSnapshot outbox = jdbc.query("""
                    SELECT SUM(status IN ('PENDING', 'SENDING')) AS backlog,
                        SUM(status = 'UNKNOWN') AS unknown_count,
                        SUM(status = 'FAILED') AS failed_count,
                        MIN(CASE WHEN status IN ('PENDING', 'SENDING') THEN created_at ELSE NULL END) AS oldest
                    FROM ilink_outbox_parts
                    """, rs -> {
                rs.next();
                return new QueueSnapshot(rs.getLong("backlog"), rs.getLong("unknown_count"),
                        rs.getLong("failed_count"), instant(rs.getTimestamp("oldest")));
            });
            long inboxAge = ageSeconds(inbox.oldest(), now);
            long outboxAge = ageSeconds(outbox.oldest(), now);
            inboxBacklog.set(inbox.backlog());
            inboxUnknown.set(inbox.unknown());
            inboxWaitingImage.set(inbox.secondaryCount());
            inboxOldestAgeSeconds.set(inboxAge);
            outboxPending.set(outbox.backlog());
            outboxUnknown.set(outbox.unknown());
            outboxFailed.set(outbox.secondaryCount());
            outboxOldestAgeSeconds.set(outboxAge);

            long thresholdAge = oldestWarningAge.toSeconds();
            if (inbox.unknown() > 0 || outbox.unknown() > 0) {
                log.warn("Durable iLink work needs reconciliation: inboxUnknown={}, outboxUnknown={}, "
                                + "inboxBacklog={}, outboxPending={}",
                        inbox.unknown(), outbox.unknown(), inbox.backlog(), outbox.backlog());
            } else if (inbox.backlog() >= backlogWarningThreshold || outbox.backlog() >= backlogWarningThreshold
                    || inboxAge >= thresholdAge || outboxAge >= thresholdAge) {
                log.warn("Durable iLink backlog is aging: inboxBacklog={}, inboxOldestSeconds={}, "
                                + "waitingImage={}, outboxPending={}, outboxOldestSeconds={}",
                        inbox.backlog(), inboxAge, inbox.secondaryCount(), outbox.backlog(), outboxAge);
            }
        } catch (RuntimeException failure) {
            log.error("Could not observe durable iLink backlog; database health may be degraded",
                    failure.getClass().getSimpleName());
        }
    }

    private static Instant instant(Timestamp value) { return value == null ? null : value.toInstant(); }

    private static long ageSeconds(Instant oldest, Instant now) {
        return oldest == null ? 0L : Math.max(0L, Duration.between(oldest, now).toSeconds());
    }

    private record QueueSnapshot(long backlog, long unknown, long secondaryCount, Instant oldest) { }
}
