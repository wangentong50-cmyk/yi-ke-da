package com.example.ykdsummer.fashion.persistence;

import com.example.ykdsummer.fashion.domain.FashionReferenceCorrectionBatch;
import com.example.ykdsummer.fashion.domain.FashionReferenceCorrectionItem;
import com.example.ykdsummer.fashion.domain.FashionReferenceCorrectionTarget;
import java.util.List;
import java.util.Optional;

/** Persistence boundary for approval-gated reference metadata corrections. */
public interface FashionReferenceCorrectionRepository {
    Optional<String> findBatchStatus(String batchCode, String manifestSha256);
    Optional<FashionReferenceCorrectionTarget> findTarget(FashionReferenceCorrectionItem item);
    void apply(FashionReferenceCorrectionBatch batch, List<FashionReferenceCorrectionTarget> targets);
}
