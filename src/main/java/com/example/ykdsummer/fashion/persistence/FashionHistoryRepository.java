package com.example.ykdsummer.fashion.persistence;

import java.time.Instant;
import java.util.List;

/** Read-only, current-user-scoped access to completed virtual try-on output lineage. */
public interface FashionHistoryRepository {
    List<Entry> successfulMultiImageEdits(String externalUserId, Instant fromInclusive,
                                          Instant toExclusive, int limit);

    List<Entry> successfulWardrobeTryOns(String externalUserId, Instant fromInclusive,
                                         Instant toExclusive, int limit);

    record Entry(
            Kind kind,
            Instant completedAt,
            String description,
            String resultAssetId,
            int resultVersion
    ) { }

    enum Kind { MULTI_IMAGE_EDIT, WARDROBE_TRY_ON }
}
