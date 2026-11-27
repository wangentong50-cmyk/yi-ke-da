package com.example.ykdsummer.fashion.persistence;

import java.time.Instant;
import java.util.Optional;

/** Durable user-scoped identity for the garment currently being paired. */
public interface FashionGarmentAnchorRepository {
    void save(String externalUserId, Anchor anchor);
    Optional<Anchor> latest(String externalUserId);
    void clear(String externalUserId);

    record Anchor(
            String sourceScope,
            long wardrobeItemId,
            String candidateCode,
            String displayName,
            String role,
            String categoryCode,
            String colorPrimary,
            String assetOwner,
            String assetId,
            int assetVersion,
            String imageSha256,
            Instant selectedAt,
            Instant expiresAt
    ) { }
}
