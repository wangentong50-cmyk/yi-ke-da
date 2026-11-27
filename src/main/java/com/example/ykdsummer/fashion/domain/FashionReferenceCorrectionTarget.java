package com.example.ykdsummer.fashion.domain;

import java.util.List;

/** Stable DB target resolved from cutout SHA plus item identity during preflight. */
public record FashionReferenceCorrectionTarget(
        String correctionId,
        long referenceLookId,
        long garmentId,
        String referenceCode,
        int itemIndex,
        String categoryCode,
        String cutoutSha256,
        String displayName,
        String subCategoryCode,
        String colorPrimary,
        String fitCode,
        String patternCode,
        String silhouetteCode,
        String lengthCode,
        String sleeveCode,
        String collarCode,
        String closureCode,
        String legShapeCode,
        List<String> materialTags,
        String attributesJson
) {
    public FashionReferenceCorrectionTarget {
        materialTags = materialTags == null ? List.of() : List.copyOf(materialTags);
    }

    /** Compatibility constructor for callers that predate structured fit/length guards. */
    public FashionReferenceCorrectionTarget(String correctionId, long referenceLookId, long garmentId,
            String referenceCode, int itemIndex, String categoryCode, String cutoutSha256, String displayName,
            String subCategoryCode, String colorPrimary, List<String> materialTags, String attributesJson) {
        this(correctionId, referenceLookId, garmentId, referenceCode, itemIndex, categoryCode, cutoutSha256,
                displayName, subCategoryCode, colorPrimary, "", "", "", "", "", "", "", "",
                materialTags, attributesJson);
    }
}
