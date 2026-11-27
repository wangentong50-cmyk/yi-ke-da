package com.example.ykdsummer.fashion.application;

import java.util.List;

/** Structured output of a read-only recommendation review. */
public record OutfitRecommendationCriticReview(
        List<String> blockingIssues,
        List<String> warnings,
        List<Integer> candidateIndexes
) {
    public OutfitRecommendationCriticReview(List<String> blockingIssues, List<String> warnings) {
        this(blockingIssues, warnings, List.of());
    }

    public OutfitRecommendationCriticReview {
        blockingIssues = blockingIssues == null ? List.of() : List.copyOf(blockingIssues);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
        candidateIndexes = candidateIndexes == null ? List.of() : List.copyOf(candidateIndexes);
    }

    public boolean accepted() {
        return blockingIssues.isEmpty();
    }
}
