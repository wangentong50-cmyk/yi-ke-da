package com.example.ykdsummer.fashion.persistence;

import java.time.Instant;
import java.util.Optional;

/** Durable state for the currently quoted external fashion anchor. */
public interface FashionExternalSelectionRepository {

    void saveAnchor(String externalUserId, Anchor anchor);

    Optional<Anchor> latestAnchor(String externalUserId);

    void clear(String externalUserId);

    record Anchor(
            String candidateCode,
            String lookReferenceCode,
            long lookId,
            int sourceItemIndex,
            String imageSha256,
            String imageAssetId,
            int imageAssetVersion,
            Instant selectedAt,
            Instant expiresAt
    ) { }
}
