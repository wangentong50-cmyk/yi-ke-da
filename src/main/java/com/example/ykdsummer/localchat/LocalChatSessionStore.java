package com.example.ykdsummer.localchat;

import java.time.Instant;
import java.util.Optional;

/** Server-side mapping for an opaque browser cookie to its scoped guest identity. */
public interface LocalChatSessionStore {
    void create(String sessionKeyHash, String scopedUserId, Instant now, Instant expiresAt);
    Optional<Session> active(String sessionKeyHash, Instant now);
    boolean touch(String sessionKeyHash, Instant now, Instant expiresAt);

    record Session(String sessionKeyHash, String scopedUserId, Instant createdAt,
                   Instant lastSeenAt, Instant expiresAt) { }
}
