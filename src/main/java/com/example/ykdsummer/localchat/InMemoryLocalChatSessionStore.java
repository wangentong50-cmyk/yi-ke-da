package com.example.ykdsummer.localchat;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Repository;

/** Development-only session store. Production mode requires the MySQL implementation. */
@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "false", matchIfMissing = true)
public class InMemoryLocalChatSessionStore implements LocalChatSessionStore {
    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();

    @Override
    public void create(String keyHash, String userId, Instant now, Instant expiresAt) {
        sessions.put(keyHash, new Session(keyHash, userId, now, now, expiresAt));
    }

    @Override
    public Optional<Session> active(String keyHash, Instant now) {
        Session session = sessions.get(keyHash);
        if (session == null) return Optional.empty();
        if (!session.expiresAt().isAfter(now)) {
            sessions.remove(keyHash, session);
            return Optional.empty();
        }
        return Optional.of(session);
    }

    @Override
    public boolean touch(String keyHash, Instant now, Instant expiresAt) {
        return sessions.computeIfPresent(keyHash, (ignored, current) -> current.expiresAt().isAfter(now)
                ? new Session(keyHash, current.scopedUserId(), current.createdAt(), now, expiresAt) : null) != null;
    }
}
