package com.example.ykdsummer.fashion.application;

import java.util.List;

/**
 * Bounded evidence for one candidate considered by the external-reference
 * retrieval pipeline.  It is deliberately separate from the user-facing
 * candidate so diagnostics can include rejected rows without returning them.
 */
public record FashionCandidateRetrievalEvidence(
        String candidateCode,
        String sourceScope,
        String retrievalChannel,
        int sourceRank,
        double score,
        String categoryCode,
        String subCategoryCode,
        String colorPrimary,
        String fitCode,
        String silhouetteCode,
        String lengthCode,
        String patternCode,
        String sleeveCode,
        String collarCode,
        String closureCode,
        String legShapeCode,
        List<String> materialTags,
        boolean categoryMatched,
        boolean hardMatched,
        String matchMode,
        String filterReason,
        FashionCandidateScoreBreakdown scoreBreakdown
) {
    /** Compatibility constructor for pre-reranking evidence callers. */
    public FashionCandidateRetrievalEvidence(
            String candidateCode,
            String sourceScope,
            String retrievalChannel,
            int sourceRank,
            double score,
            String categoryCode,
            String subCategoryCode,
            String colorPrimary,
            String fitCode,
            String silhouetteCode,
            String lengthCode,
            String patternCode,
            String sleeveCode,
            String collarCode,
            String closureCode,
            String legShapeCode,
            List<String> materialTags,
            boolean categoryMatched,
            boolean hardMatched,
            String matchMode,
            String filterReason
    ) {
        this(candidateCode, sourceScope, retrievalChannel, sourceRank, score, categoryCode, subCategoryCode,
                colorPrimary, fitCode, silhouetteCode, lengthCode, patternCode, sleeveCode, collarCode,
                closureCode, legShapeCode, materialTags, categoryMatched, hardMatched, matchMode, filterReason,
                FashionCandidateScoreBreakdown.unscored(score));
    }

    public FashionCandidateRetrievalEvidence {
        candidateCode = safe(candidateCode);
        sourceScope = safe(sourceScope);
        retrievalChannel = safe(retrievalChannel);
        sourceRank = Math.max(0, sourceRank);
        score = Double.isFinite(score) ? score : -1d;
        categoryCode = safe(categoryCode);
        subCategoryCode = safe(subCategoryCode);
        colorPrimary = safe(colorPrimary);
        fitCode = safe(fitCode);
        silhouetteCode = safe(silhouetteCode);
        lengthCode = safe(lengthCode);
        patternCode = safe(patternCode);
        sleeveCode = safe(sleeveCode);
        collarCode = safe(collarCode);
        closureCode = safe(closureCode);
        legShapeCode = safe(legShapeCode);
        materialTags = materialTags == null ? List.of() : materialTags.stream()
                .filter(value -> value != null && !value.isBlank()).toList();
        matchMode = safe(matchMode);
        filterReason = safe(filterReason);
        scoreBreakdown = scoreBreakdown == null
                ? FashionCandidateScoreBreakdown.unscored(score) : scoreBreakdown;
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }
}
