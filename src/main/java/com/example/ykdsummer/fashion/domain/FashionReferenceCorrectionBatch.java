package com.example.ykdsummer.fashion.domain;

import java.util.List;

/** A versioned, approval-gated correction manifest for public reference garments. */
public record FashionReferenceCorrectionBatch(
        String batchCode,
        String status,
        String sourceFile,
        String sourceSheet,
        String sourceRange,
        String manifestSha256,
        List<FashionReferenceCorrectionItem> items
) {
    public FashionReferenceCorrectionBatch {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
