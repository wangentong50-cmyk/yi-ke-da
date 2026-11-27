package com.example.ykdsummer.fashion.application;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * Keeps recent confirmation references per user so a later turn can identify a retry or result
 * question. It stores references only; the database remains authoritative for success.
 */
@Component
public class WardrobeConfirmationReferenceStore {
    private static final Duration RETENTION = Duration.ofMinutes(10);
    private static final int MAX_REFERENCES = 8;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    public void remember(String userId, List<WardrobeConfirmationRequest.Attempt> attempts) {
        if (userId == null || userId.isBlank() || attempts == null || attempts.isEmpty()) return;
        List<WardrobeConfirmationRequest.Attempt> bounded = attempts.stream()
                .filter(attempt -> attempt != null && attempt.operationId() != null)
                .limit(MAX_REFERENCES)
                .toList();
        if (!bounded.isEmpty()) entries.put(userId, new Entry(Instant.now(), bounded));
    }

    public List<WardrobeConfirmationRequest.Attempt> recent(String userId) {
        if (userId == null || userId.isBlank()) return List.of();
        Entry entry = entries.get(userId);
        if (entry == null) return List.of();
        if (entry.recordedAt().plus(RETENTION).isBefore(Instant.now())) {
            entries.remove(userId, entry);
            return List.of();
        }
        return entry.attempts();
    }

    public void clear(String userId) {
        if (userId != null) entries.remove(userId);
    }

    private record Entry(Instant recordedAt, List<WardrobeConfirmationRequest.Attempt> attempts) { }
}
