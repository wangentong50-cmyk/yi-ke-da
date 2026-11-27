package com.example.ykdsummer.fashion.persistence;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

/** Durable short-lived action state for the latest wardrobe recommendation conversation. */
public interface FashionRecommendationActionRepository {
    void open(String externalUserId, String recommendationId, Instant expiresAt);
    void awaitExternalPermission(String externalUserId, String recommendationId, Instant expiresAt);
    Optional<PersistedAction> latest(String externalUserId);
    void select(String externalUserId, String recommendationId, String optionId, int optionRank,
                Set<Long> itemIds, Instant expiresAt);
    void confirmTryOn(String externalUserId, String recommendationId, Instant at);
    void markTryOnRunning(String externalUserId, String recommendationId, Instant at);
    void clear(String externalUserId);

    record PersistedAction(
            String recommendationId,
            String status,
            String selectedOptionId,
            int selectedOptionRank,
            Set<Long> selectedItemIds,
            Instant expiresAt
    ) { }
}
