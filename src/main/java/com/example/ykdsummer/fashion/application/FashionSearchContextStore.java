package com.example.ykdsummer.fashion.application;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Short-lived refinement state. It is keyed by the current external user and is never persisted as wardrobe data.
 */
@Component
public class FashionSearchContextStore {
    private final Cache<String, FashionSearchContext> contexts = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterAccess(Duration.ofMinutes(30))
            .build();

    public Optional<FashionSearchContext> last(String userId) {
        return validUser(userId) ? Optional.ofNullable(contexts.getIfPresent(userId)) : Optional.empty();
    }

    public void remember(String userId, FashionSearchContext context) {
        if (validUser(userId) && context != null) contexts.put(userId, context);
    }

    public void clear(String userId) {
        if (validUser(userId)) contexts.invalidate(userId);
    }

    private static boolean validUser(String userId) {
        return userId != null && !userId.isBlank() && !"unknown".equalsIgnoreCase(userId);
    }
}
