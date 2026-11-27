package com.example.ykdsummer.reminder.persistence;

import java.time.Instant;
import java.util.Optional;

/** Durable, non-public storage for the latest iLink reply context of a chat user. */
public interface ILinkReplyContextPersistence {
    void save(String externalUserId, String contextToken);

    default void save(String externalUserId, String contextToken, Instant observedAt) {
        save(externalUserId, contextToken);
    }
    Optional<String> find(String externalUserId);

    default Optional<StoredContext> findSnapshot(String externalUserId) {
        return find(externalUserId).map(token -> new StoredContext(token, Instant.EPOCH));
    }

    record StoredContext(String contextToken, Instant observedAt) { }
}
