package com.example.ykdsummer.fashion.persistence;

import java.time.Instant;
import java.util.List;

/** Durable short-lived mapping from a bot-sent image to its real fashion candidate. */
public interface FashionSentArtifactBindingRepository {

    void save(String externalUserId, FashionSentArtifactBinding binding);

    List<FashionSentArtifactBinding> findRecent(String externalUserId, String imageSha256, Instant now);

    record FashionSentArtifactBinding(
            String sourceScope,
            String candidateCode,
            String lookReferenceCode,
            long lookId,
            int sourceItemIndex,
            String imageSha256,
            String imageAssetId,
            int imageAssetVersion,
            int displayRank,
            Instant sentAt,
            Instant expiresAt
    ) { }
}
