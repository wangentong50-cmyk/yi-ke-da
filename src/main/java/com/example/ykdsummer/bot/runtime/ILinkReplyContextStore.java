package com.example.ykdsummer.bot.runtime;

import com.example.ykdsummer.reminder.persistence.ILinkReplyContextPersistence;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 保存近期微信会话的回信上下文，供后台任务主动发送结果。 */
@Component
public class ILinkReplyContextStore {
    private static final Logger log = LoggerFactory.getLogger(ILinkReplyContextStore.class);
    private final Cache<String, Snapshot> contexts = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterAccess(Duration.ofHours(2))
            .build();
    private final ObjectProvider<ILinkReplyContextPersistence> persistentContexts;
    private final ILinkContextTokenPolicy tokenPolicy;

    /** Supports focused unit tests where MySQL persistence is intentionally absent. */
    public ILinkReplyContextStore() {
        this.persistentContexts = null;
        this.tokenPolicy = new ILinkContextTokenPolicy(Duration.ofHours(1));
    }

    @Autowired
    public ILinkReplyContextStore(ObjectProvider<ILinkReplyContextPersistence> persistentContexts,
                                  ILinkContextTokenPolicy tokenPolicy) {
        this.persistentContexts = persistentContexts;
        this.tokenPolicy = tokenPolicy;
    }

    public void remember(String userId, String contextToken) {
        remember(userId, contextToken, Instant.now());
    }

    public void remember(String userId, String contextToken, Instant observedAt) {
        String user = safe(userId);
        String context = safe(contextToken);
        if (!user.isBlank() && !context.isBlank()) {
            Instant timestamp = observedAt == null ? Instant.now() : observedAt;
            contexts.put(user, new Snapshot(context, timestamp));
            ILinkReplyContextPersistence persistence = persistence();
            if (persistence != null) {
                try {
                    persistence.save(user, context, timestamp);
                } catch (RuntimeException exception) {
                    // An inbound iLink reply must still work when local persistence is temporarily unavailable.
                    log.warn("Could not persist iLink reply context for user={}", anonymize(user), exception);
                }
            }
        }
    }

    public Optional<String> find(String userId) {
        return findSnapshot(userId).map(Snapshot::contextToken);
    }

    public Optional<Snapshot> findSnapshot(String userId) {
        String user = safe(userId);
        Snapshot cached = contexts.getIfPresent(user);
        if (cached != null) {
            if (tokenPolicy.isFresh(cached.observedAt(), Instant.now())) return Optional.of(cached);
            contexts.invalidate(user);
            return Optional.empty();
        }
        ILinkReplyContextPersistence persistence = persistence();
        if (persistence == null || user.isBlank()) return Optional.empty();
        try {
            Optional<ILinkReplyContextPersistence.StoredContext> restored = persistence.findSnapshot(user);
            return restored.filter(value -> tokenPolicy.isFresh(value.observedAt(), Instant.now())).map(value -> {
                Snapshot snapshot = new Snapshot(value.contextToken(), value.observedAt());
                contexts.put(user, snapshot);
                return snapshot;
            });
        } catch (RuntimeException exception) {
            log.warn("Could not restore iLink reply context for user={}", anonymize(user), exception);
            return Optional.empty();
        }
    }

    private ILinkReplyContextPersistence persistence() {
        return persistentContexts == null ? null : persistentContexts.getIfAvailable();
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }

    private static String anonymize(String userId) {
        return userId == null ? "unknown" : Integer.toHexString(userId.hashCode());
    }

    public record Snapshot(String contextToken, Instant observedAt) { }
}
