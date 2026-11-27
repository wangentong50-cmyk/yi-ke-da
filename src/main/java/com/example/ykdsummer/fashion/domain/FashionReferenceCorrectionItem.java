package com.example.ykdsummer.fashion.domain;

import java.util.List;

/** One immutable old-value/new-value correction request. */
public record FashionReferenceCorrectionItem(
        String correctionId,
        String reviewId,
        String jobId,
        int itemIndex,
        String categoryCode,
        String cutoutSha256,
        String oldDisplayName,
        String newDisplayName,
        String oldSubCategoryCode,
        String newSubCategoryCode,
        String oldColorPrimary,
        String newColorPrimary,
        String oldFitCode,
        String newFitCode,
        String oldPatternCode,
        String newPatternCode,
        String oldSilhouetteCode,
        String newSilhouetteCode,
        String oldLengthCode,
        String newLengthCode,
        String oldSleeveCode,
        String newSleeveCode,
        String oldCollarCode,
        String newCollarCode,
        String oldClosureCode,
        String newClosureCode,
        String oldLegShapeCode,
        String newLegShapeCode,
        List<String> oldMaterialTags,
        List<String> newMaterialTags,
        String confidence,
        String evidence,
        String status,
        String cleanOldDisplayName,
        String cleanOldSubCategoryCode,
        String cleanOldColorPrimary,
        String cleanOldFitCode,
        String cleanOldPatternCode,
        String cleanOldSilhouetteCode,
        String cleanOldLengthCode,
        String cleanOldSleeveCode,
        String cleanOldCollarCode,
        String cleanOldClosureCode,
        String cleanOldLegShapeCode,
        List<String> cleanOldMaterialTags
) {
    public FashionReferenceCorrectionItem {
        oldFitCode = safe(oldFitCode);
        newFitCode = safe(newFitCode);
        oldPatternCode = safe(oldPatternCode);
        newPatternCode = safe(newPatternCode);
        oldSilhouetteCode = safe(oldSilhouetteCode);
        newSilhouetteCode = safe(newSilhouetteCode);
        oldLengthCode = safe(oldLengthCode);
        newLengthCode = safe(newLengthCode);
        oldSleeveCode = safe(oldSleeveCode);
        newSleeveCode = safe(newSleeveCode);
        oldCollarCode = safe(oldCollarCode);
        newCollarCode = safe(newCollarCode);
        oldClosureCode = safe(oldClosureCode);
        newClosureCode = safe(newClosureCode);
        oldLegShapeCode = safe(oldLegShapeCode);
        newLegShapeCode = safe(newLegShapeCode);
        oldMaterialTags = oldMaterialTags == null ? List.of() : List.copyOf(oldMaterialTags);
        newMaterialTags = newMaterialTags == null ? List.of() : List.copyOf(newMaterialTags);
        cleanOldDisplayName = fallback(cleanOldDisplayName, oldDisplayName);
        cleanOldSubCategoryCode = fallback(cleanOldSubCategoryCode, oldSubCategoryCode);
        cleanOldColorPrimary = fallback(cleanOldColorPrimary, oldColorPrimary);
        cleanOldFitCode = fallback(cleanOldFitCode, oldFitCode);
        cleanOldPatternCode = fallback(cleanOldPatternCode, oldPatternCode);
        cleanOldSilhouetteCode = fallback(cleanOldSilhouetteCode, oldSilhouetteCode);
        cleanOldLengthCode = fallback(cleanOldLengthCode, oldLengthCode);
        cleanOldSleeveCode = fallback(cleanOldSleeveCode, oldSleeveCode);
        cleanOldCollarCode = fallback(cleanOldCollarCode, oldCollarCode);
        cleanOldClosureCode = fallback(cleanOldClosureCode, oldClosureCode);
        cleanOldLegShapeCode = fallback(cleanOldLegShapeCode, oldLegShapeCode);
        cleanOldMaterialTags = cleanOldMaterialTags == null
                ? oldMaterialTags : List.copyOf(cleanOldMaterialTags);
    }

    /** Compatibility constructor for manifests and tests created before dual-baseline reconciliation. */
    public FashionReferenceCorrectionItem(
            String correctionId,
            String reviewId,
            String jobId,
            int itemIndex,
            String categoryCode,
            String cutoutSha256,
            String oldDisplayName,
            String newDisplayName,
            String oldSubCategoryCode,
            String newSubCategoryCode,
            String oldColorPrimary,
            String newColorPrimary,
            String oldFitCode,
            String newFitCode,
            String oldPatternCode,
            String newPatternCode,
            String oldSilhouetteCode,
            String newSilhouetteCode,
            String oldLengthCode,
            String newLengthCode,
            List<String> oldMaterialTags,
            List<String> newMaterialTags,
            String confidence,
            String evidence,
            String status
    ) {
        this(correctionId, reviewId, jobId, itemIndex, categoryCode, cutoutSha256,
                oldDisplayName, newDisplayName, oldSubCategoryCode, newSubCategoryCode,
                oldColorPrimary, newColorPrimary, oldFitCode, newFitCode,
                oldPatternCode, newPatternCode, oldSilhouetteCode, newSilhouetteCode,
                oldLengthCode, newLengthCode, "", "", "", "", "", "", "", "",
                oldMaterialTags, newMaterialTags,
                confidence, evidence, status,
                oldDisplayName, oldSubCategoryCode, oldColorPrimary, oldFitCode,
                oldPatternCode, oldSilhouetteCode, oldLengthCode, "", "", "", "", oldMaterialTags);
    }

    private static String safe(String value) {
        return value == null ? "" : value.strip();
    }

    private static String fallback(String value, String fallback) {
        return safe(value).isBlank() ? safe(fallback) : safe(value);
    }
}
