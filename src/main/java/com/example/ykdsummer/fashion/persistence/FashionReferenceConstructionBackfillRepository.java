package com.example.ykdsummer.fashion.persistence;

import java.util.List;
import java.util.Optional;

/** Persistence boundary for the identity-safe construction-attribute backfill. */
public interface FashionReferenceConstructionBackfillRepository {
    Optional<BatchState> findBatch(String batchCode);
    List<CurrentGarment> findByJobId(String jobId);
    void apply(String batchCode, String manifestSha256, List<BackfillWrite> writes);

    record BatchState(String manifestSha256, int itemCount, String status) { }

    record CurrentGarment(long garmentId, String jobId, int itemIndex, String categoryCode,
            String cutoutSha256, String sleeveCode, String collarCode, String closureCode,
            String legShapeCode) { }

    record BackfillWrite(CurrentGarment current, String sleeveCode, String collarCode,
            String closureCode, String legShapeCode) { }
}
