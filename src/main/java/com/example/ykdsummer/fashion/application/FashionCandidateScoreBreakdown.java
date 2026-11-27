package com.example.ykdsummer.fashion.application;

import java.util.List;

/** Explainable deterministic reranking contributions for one retrieval candidate. */
public record FashionCandidateScoreBreakdown(
        double semanticScore,
        double colorContribution,
        double fitContribution,
        double styleContribution,
        double seasonContribution,
        double occasionContribution,
        double fabricContribution,
        double confidenceContribution,
        double preferenceContribution,
        double duplicatePenalty,
        double finalScore,
        List<String> signals
) {
    public FashionCandidateScoreBreakdown {
        semanticScore = finite(semanticScore);
        colorContribution = finite(colorContribution);
        fitContribution = finite(fitContribution);
        styleContribution = finite(styleContribution);
        seasonContribution = finite(seasonContribution);
        occasionContribution = finite(occasionContribution);
        fabricContribution = finite(fabricContribution);
        confidenceContribution = finite(confidenceContribution);
        preferenceContribution = finite(preferenceContribution);
        duplicatePenalty = Math.min(0d, finite(duplicatePenalty));
        finalScore = finite(finalScore);
        signals = signals == null ? List.of() : signals.stream()
                .filter(value -> value != null && !value.isBlank()).distinct().toList();
    }

    public static FashionCandidateScoreBreakdown unscored(double rawScore) {
        double semantic = rawScore < 0d ? 0d : finite(rawScore);
        return new FashionCandidateScoreBreakdown(
                semantic, 0d, 0d, 0d, 0d, 0d, 0d, 0d, 0d, 0d, semantic,
                semantic > 0d ? List.of("SEMANTIC_VECTOR") : List.of("STRUCTURED_FALLBACK"));
    }

    /** Compatibility constructor for score breakdowns created before preference reranking. */
    public FashionCandidateScoreBreakdown(double semanticScore, double colorContribution,
            double fitContribution, double styleContribution, double seasonContribution,
            double occasionContribution, double fabricContribution, double confidenceContribution,
            double duplicatePenalty, double finalScore, List<String> signals) {
        this(semanticScore, colorContribution, fitContribution, styleContribution, seasonContribution,
                occasionContribution, fabricContribution, confidenceContribution, 0d, duplicatePenalty,
                finalScore, signals);
    }

    private static double finite(double value) {
        return Double.isFinite(value) ? value : 0d;
    }
}
