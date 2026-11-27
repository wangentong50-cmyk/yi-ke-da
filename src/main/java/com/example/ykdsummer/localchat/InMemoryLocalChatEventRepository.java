package com.example.ykdsummer.localchat;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

/** Process-local event storage used only when the application runs without MySQL. */
@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "false", matchIfMissing = true)
public class InMemoryLocalChatEventRepository implements LocalChatEventRepository {
    private static final int MAX_EVENTS_PER_SESSION = 48;
    private final AtomicLong ids = new AtomicLong();
    private final Cache<String, ArrayDeque<LocalChatEventStore.LocalChatEvent>> events = Caffeine.newBuilder()
            .maximumSize(2_000)
            .expireAfterAccess(Duration.ofHours(2))
            .build();

    @Override
    public LocalChatEventStore.LocalChatEvent append(
            String userId, String eventKey, String type, String taskId, String text,
            String assetId, int assetVersion, Instant createdAt
    ) {
        ArrayDeque<LocalChatEventStore.LocalChatEvent> queue = events.get(userId, ignored -> new ArrayDeque<>());
        synchronized (queue) {
            LocalChatEventStore.LocalChatEvent prior = queue.stream()
                    .filter(value -> value.eventKey().equals(eventKey)).findFirst().orElse(null);
            if (prior != null) return prior;
            LocalChatEventStore.LocalChatEvent event = new LocalChatEventStore.LocalChatEvent(
                    ids.incrementAndGet(), eventKey, type, taskId, text, assetId, assetVersion, createdAt);
            queue.addLast(event);
            while (queue.size() > MAX_EVENTS_PER_SESSION) queue.removeFirst();
            return event;
        }
    }

    @Override
    public List<LocalChatEventStore.LocalChatEvent> after(String userId, long cursor) {
        ArrayDeque<LocalChatEventStore.LocalChatEvent> queue = events.getIfPresent(userId);
        if (queue == null) return List.of();
        synchronized (queue) {
            return queue.stream().filter(event -> event.id() > cursor).toList();
        }
    }

    @Override
    public void clear(String userId) {
        events.invalidate(userId);
    }
}
