package com.example.ykdsummer.fashion.application;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/** Bounded feedback memory used for immediate analysis and later evaluation export. */
@Component
public class FashionSearchFeedbackRecorder {
    private static final int MAX_EVENTS_PER_USER = 100;
    private final Cache<String, Deque<FashionSearchFeedbackEvent>> events = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterAccess(Duration.ofHours(24))
            .build();

    public void record(String userId, FashionSearchFeedbackEvent event) {
        if (!validUser(userId) || event == null) return;
        Deque<FashionSearchFeedbackEvent> userEvents = events.get(userId, ignored -> new ArrayDeque<>());
        synchronized (userEvents) {
            userEvents.addLast(event);
            while (userEvents.size() > MAX_EVENTS_PER_USER) userEvents.removeFirst();
        }
    }

    public List<FashionSearchFeedbackEvent> recent(String userId, int limit) {
        if (!validUser(userId)) return List.of();
        Deque<FashionSearchFeedbackEvent> userEvents = events.getIfPresent(userId);
        if (userEvents == null) return List.of();
        int bounded = Math.max(1, Math.min(limit, MAX_EVENTS_PER_USER));
        synchronized (userEvents) {
            List<FashionSearchFeedbackEvent> result = new ArrayList<>(userEvents);
            int from = Math.max(0, result.size() - bounded);
            return List.copyOf(result.subList(from, result.size()));
        }
    }

    public Optional<FashionSearchFeedbackEvent> latest(String userId) {
        List<FashionSearchFeedbackEvent> recent = recent(userId, 1);
        return recent.isEmpty() ? Optional.empty() : Optional.of(recent.getFirst());
    }

    public void clear(String userId) {
        if (validUser(userId)) events.invalidate(userId);
    }

    private static boolean validUser(String userId) {
        return userId != null && !userId.isBlank() && !"unknown".equalsIgnoreCase(userId);
    }
}
