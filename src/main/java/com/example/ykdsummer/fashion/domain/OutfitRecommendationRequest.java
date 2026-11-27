package com.example.ykdsummer.fashion.domain;

import java.util.List;

/** User-scoped input for one deterministic wardrobe recommendation run. */
public record OutfitRecommendationRequest(
        String externalUserId,
        long anchorWardrobeItemId,
        List<String> occasionTags,
        List<String> seasonTags,
        String weatherSummary,
        List<String> styleTags,
        String targetTime,
        int maxResults,
        OutfitRecommendationConstraints constraints
) {
    private static final int MAX_INTERNAL_RESULTS = 50;

    public OutfitRecommendationRequest {
        externalUserId = safe(externalUserId);
        occasionTags = copy(occasionTags);
        seasonTags = copy(seasonTags);
        weatherSummary = safe(weatherSummary);
        styleTags = copy(styleTags);
        targetTime = safe(targetTime);
        maxResults = Math.max(1, Math.min(maxResults, MAX_INTERNAL_RESULTS));
        constraints = constraints == null ? OutfitRecommendationConstraints.empty() : constraints;
    }

    public OutfitRecommendationRequest(
            String externalUserId, long anchorWardrobeItemId, List<String> occasionTags,
            List<String> seasonTags, String weatherSummary, List<String> styleTags,
            String targetTime, int maxResults
    ) {
        this(externalUserId, anchorWardrobeItemId, occasionTags, seasonTags, weatherSummary,
                styleTags, targetTime, maxResults, OutfitRecommendationConstraints.empty());
    }

    private static List<String> copy(List<String> values) {
        return values == null ? List.of() : values.stream().map(OutfitRecommendationRequest::safe)
                .filter(value -> !value.isBlank()).distinct().toList();
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }
}
