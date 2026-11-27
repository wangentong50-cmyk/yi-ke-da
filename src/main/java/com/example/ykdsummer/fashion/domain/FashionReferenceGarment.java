package com.example.ykdsummer.fashion.domain;

import java.math.BigDecimal;
import java.util.List;

/** One normalized garment inside a platform-owned public outfit reference. */
public record FashionReferenceGarment(
        long id,
        long referenceLookId,
        int itemIndex,
        String displayName,
        String categoryCode,
        String subCategoryCode,
        String targetGender,
        String colorPrimary,
        List<String> secondaryColors,
        List<String> accentColors,
        List<String> styleTags,
        String fitCode,
        String patternCode,
        String silhouetteCode,
        String lengthCode,
        String sleeveCode,
        String collarCode,
        String closureCode,
        String legShapeCode,
        String thicknessCode,
        String breathabilityCode,
        List<String> materialTags,
        List<String> seasonTags,
        List<String> occasionTags,
        int formalityLevel,
        String visibilityStatus,
        BigDecimal visibleRatio,
        BigDecimal confidence,
        String attributesJson,
        String cutoutAssetId,
        int cutoutAssetVersion,
        String cutoutAssetMediaType,
        String cutoutStatus,
        String cutoutSourcePath,
        String cutoutSha256,
        String cutoutModel,
        BigDecimal cutoutDurationSeconds,
        String cutoutError,
        String sourceNumber,
        String jobId,
        String annotationAuditJson
) {
    public FashionReferenceGarment {
        sourceNumber = sourceNumber == null ? "" : sourceNumber;
        jobId = jobId == null ? "" : jobId;
        annotationAuditJson = annotationAuditJson == null ? "{}" : annotationAuditJson;
    }

    /** Compatibility constructor for the pre-fabric-properties full record shape. */
    public FashionReferenceGarment(long id, long referenceLookId, int itemIndex, String displayName,
            String categoryCode, String subCategoryCode, String targetGender, String colorPrimary,
            List<String> secondaryColors, List<String> accentColors, List<String> styleTags, String fitCode,
            String patternCode, String silhouetteCode, String lengthCode, String sleeveCode, String collarCode,
            String closureCode, String legShapeCode, List<String> materialTags, List<String> seasonTags,
            List<String> occasionTags, int formalityLevel, String visibilityStatus, BigDecimal visibleRatio,
            BigDecimal confidence, String attributesJson, String cutoutAssetId, int cutoutAssetVersion,
            String cutoutAssetMediaType, String cutoutStatus, String cutoutSourcePath, String cutoutSha256,
            String cutoutModel, BigDecimal cutoutDurationSeconds, String cutoutError,
            String sourceNumber, String jobId, String annotationAuditJson) {
        this(id, referenceLookId, itemIndex, displayName, categoryCode, subCategoryCode, targetGender,
                colorPrimary, secondaryColors, accentColors, styleTags, fitCode, patternCode, silhouetteCode,
                lengthCode, sleeveCode, collarCode, closureCode, legShapeCode, "", "", materialTags,
                seasonTags, occasionTags, formalityLevel, visibilityStatus, visibleRatio, confidence,
                attributesJson, cutoutAssetId, cutoutAssetVersion, cutoutAssetMediaType, cutoutStatus,
                cutoutSourcePath, cutoutSha256, cutoutModel, cutoutDurationSeconds, cutoutError,
                sourceNumber, jobId, annotationAuditJson);
    }

    /** Compatibility constructor for records that do not have a cutout asset yet. */
    public FashionReferenceGarment(long id, long referenceLookId, int itemIndex, String displayName,
            String categoryCode, String subCategoryCode, String targetGender, String colorPrimary,
            List<String> secondaryColors, List<String> accentColors, List<String> styleTags, String fitCode,
            String patternCode, String silhouetteCode, String lengthCode, List<String> materialTags,
            List<String> seasonTags, List<String> occasionTags, int formalityLevel, String visibilityStatus,
            BigDecimal visibleRatio, BigDecimal confidence, String attributesJson) {
        this(id, referenceLookId, itemIndex, displayName, categoryCode, subCategoryCode, targetGender, colorPrimary,
                secondaryColors, accentColors, styleTags, fitCode, patternCode, silhouetteCode, lengthCode,
                "", "", "", "", "", "", materialTags, seasonTags, occasionTags, formalityLevel, visibilityStatus, visibleRatio, confidence,
                attributesJson, "", 0, "image/png", "PENDING", "", "", "", BigDecimal.ZERO, "", "", "", "{}");
    }

    /** Constructor for structured construction attributes without cutout metadata. */
    public FashionReferenceGarment(long id, long referenceLookId, int itemIndex, String displayName,
            String categoryCode, String subCategoryCode, String targetGender, String colorPrimary,
            List<String> secondaryColors, List<String> accentColors, List<String> styleTags, String fitCode,
            String patternCode, String silhouetteCode, String lengthCode, String sleeveCode, String collarCode,
            String closureCode, String legShapeCode, List<String> materialTags, List<String> seasonTags,
            List<String> occasionTags, int formalityLevel, String visibilityStatus, BigDecimal visibleRatio,
            BigDecimal confidence, String attributesJson) {
        this(id, referenceLookId, itemIndex, displayName, categoryCode, subCategoryCode, targetGender, colorPrimary,
                secondaryColors, accentColors, styleTags, fitCode, patternCode, silhouetteCode, lengthCode,
                sleeveCode, collarCode, closureCode, legShapeCode, "", "", materialTags, seasonTags, occasionTags,
                formalityLevel, visibilityStatus, visibleRatio, confidence, attributesJson,
                "", 0, "image/png", "PENDING", "", "", "", BigDecimal.ZERO, "", "", "", "{}");
    }

    /** Compatibility constructor for callers that already provide cutout metadata. */
    public FashionReferenceGarment(long id, long referenceLookId, int itemIndex, String displayName,
            String categoryCode, String subCategoryCode, String targetGender, String colorPrimary,
            List<String> secondaryColors, List<String> accentColors, List<String> styleTags, String fitCode,
            String patternCode, String silhouetteCode, String lengthCode, List<String> materialTags,
            List<String> seasonTags, List<String> occasionTags, int formalityLevel, String visibilityStatus,
            BigDecimal visibleRatio, BigDecimal confidence, String attributesJson, String cutoutAssetId,
            int cutoutAssetVersion, String cutoutAssetMediaType, String cutoutStatus, String cutoutSourcePath,
            String cutoutSha256, String cutoutModel, BigDecimal cutoutDurationSeconds, String cutoutError) {
        this(id, referenceLookId, itemIndex, displayName, categoryCode, subCategoryCode, targetGender, colorPrimary,
                secondaryColors, accentColors, styleTags, fitCode, patternCode, silhouetteCode, lengthCode,
                "", "", "", "", "", "", materialTags, seasonTags, occasionTags, formalityLevel, visibilityStatus, visibleRatio, confidence,
                attributesJson, cutoutAssetId, cutoutAssetVersion, cutoutAssetMediaType, cutoutStatus,
                cutoutSourcePath, cutoutSha256, cutoutModel, cutoutDurationSeconds, cutoutError, "", "", "{}");
    }

    /** Constructor for clean-manifest identity fields. */
    public FashionReferenceGarment(long id, long referenceLookId, int itemIndex, String displayName,
            String categoryCode, String subCategoryCode, String targetGender, String colorPrimary,
            List<String> secondaryColors, List<String> accentColors, List<String> styleTags, String fitCode,
            String patternCode, String silhouetteCode, String lengthCode, String sleeveCode, String collarCode,
            String closureCode, String legShapeCode, List<String> materialTags, List<String> seasonTags,
            List<String> occasionTags, int formalityLevel, String visibilityStatus, BigDecimal visibleRatio,
            BigDecimal confidence, String attributesJson, String cutoutAssetId, int cutoutAssetVersion,
            String cutoutAssetMediaType, String cutoutStatus, String cutoutSourcePath, String cutoutSha256,
            String cutoutModel, BigDecimal cutoutDurationSeconds, String cutoutError,
            String sourceNumber, String jobId) {
        this(id, referenceLookId, itemIndex, displayName, categoryCode, subCategoryCode, targetGender, colorPrimary,
                secondaryColors, accentColors, styleTags, fitCode, patternCode, silhouetteCode, lengthCode,
                sleeveCode, collarCode, closureCode, legShapeCode, "", "", materialTags, seasonTags, occasionTags,
                formalityLevel, visibilityStatus, visibleRatio, confidence, attributesJson,
                cutoutAssetId, cutoutAssetVersion, cutoutAssetMediaType, cutoutStatus, cutoutSourcePath,
                cutoutSha256, cutoutModel, cutoutDurationSeconds, cutoutError, sourceNumber, jobId, "{}");
    }

    /** Constructor for clean-manifest identity fields without structured construction attributes. */
    public FashionReferenceGarment(long id, long referenceLookId, int itemIndex, String displayName,
            String categoryCode, String subCategoryCode, String targetGender, String colorPrimary,
            List<String> secondaryColors, List<String> accentColors, List<String> styleTags, String fitCode,
            String patternCode, String silhouetteCode, String lengthCode, List<String> materialTags,
            List<String> seasonTags, List<String> occasionTags, int formalityLevel, String visibilityStatus,
            BigDecimal visibleRatio, BigDecimal confidence, String attributesJson, String cutoutAssetId,
            int cutoutAssetVersion, String cutoutAssetMediaType, String cutoutStatus, String cutoutSourcePath,
            String cutoutSha256, String cutoutModel, BigDecimal cutoutDurationSeconds, String cutoutError,
            String sourceNumber, String jobId) {
        this(id, referenceLookId, itemIndex, displayName, categoryCode, subCategoryCode, targetGender, colorPrimary,
                secondaryColors, accentColors, styleTags, fitCode, patternCode, silhouetteCode, lengthCode,
                "", "", "", "", "", "", materialTags, seasonTags, occasionTags, formalityLevel, visibilityStatus, visibleRatio, confidence,
                attributesJson, cutoutAssetId, cutoutAssetVersion, cutoutAssetMediaType, cutoutStatus,
                cutoutSourcePath, cutoutSha256, cutoutModel, cutoutDurationSeconds, cutoutError,
                sourceNumber, jobId, "{}");
    }
}
