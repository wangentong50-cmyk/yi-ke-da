package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import com.example.ykdsummer.fashion.domain.FashionSearchExclusions;
import com.example.ykdsummer.fashion.domain.FashionSearchRelaxations;
import java.util.List;
import java.util.Set;

/** Ephemeral, user-isolated state for refining the immediately previous fashion search. */
public record FashionSearchContext(
        FashionSearchScope scope,
        String rawQuery,
        String keyword,
        String categoryCode,
        String color,
        List<String> styleTags,
        String fitCode,
        String patternCode,
        List<String> seasonTags,
        List<String> occasionTags,
        String material,
        Integer limit,
        FashionSearchExclusions exclusions,
        Set<String> allowedRelaxations
) {
    public FashionSearchContext {
        scope = scope == null ? FashionSearchScope.AMBIGUOUS : scope;
        rawQuery = safe(rawQuery);
        keyword = safe(keyword);
        categoryCode = safe(categoryCode);
        color = safe(color);
        styleTags = styleTags == null ? List.of() : styleTags.stream().map(FashionSearchContext::safe)
                .filter(value -> !value.isBlank()).toList();
        fitCode = safe(fitCode);
        patternCode = safe(patternCode);
        seasonTags = seasonTags == null ? List.of() : seasonTags.stream().map(FashionSearchContext::safe)
                .filter(value -> !value.isBlank()).toList();
        occasionTags = occasionTags == null ? List.of() : occasionTags.stream().map(FashionSearchContext::safe)
                .filter(value -> !value.isBlank()).toList();
        material = safe(material);
        limit = limit == null ? 0 : Math.max(0, limit);
        exclusions = exclusions == null ? FashionSearchExclusions.empty() : exclusions;
        allowedRelaxations = FashionSearchRelaxations.normalize(allowedRelaxations);
    }

    public FashionSearchContext(
            FashionSearchScope scope, String rawQuery, String keyword, String categoryCode, String color,
            List<String> styleTags, String fitCode, String patternCode, List<String> seasonTags,
            List<String> occasionTags, String material, Integer limit
    ) {
        this(scope, rawQuery, keyword, categoryCode, color, styleTags, fitCode, patternCode, seasonTags,
                occasionTags, material, limit, FashionSearchExclusions.empty(), Set.of());
    }

    public FashionSearchContext(
            FashionSearchScope scope, String rawQuery, String keyword, String categoryCode, String color,
            List<String> styleTags, String fitCode, String patternCode, List<String> seasonTags,
            List<String> occasionTags, String material, Integer limit, FashionSearchExclusions exclusions
    ) {
        this(scope, rawQuery, keyword, categoryCode, color, styleTags, fitCode, patternCode, seasonTags,
                occasionTags, material, limit, exclusions, Set.of());
    }

    public FashionSearchContext with(
            FashionSearchScope nextScope, String nextRawQuery, String nextKeyword, String nextCategoryCode,
            String nextColor, List<String> nextStyleTags, String nextFitCode, String nextPatternCode,
            List<String> nextSeasonTags, List<String> nextOccasionTags, String nextMaterial, Integer nextLimit
    ) {
        return new FashionSearchContext(nextScope, nextRawQuery, nextKeyword, nextCategoryCode, nextColor,
                nextStyleTags, nextFitCode, nextPatternCode, nextSeasonTags, nextOccasionTags, nextMaterial,
                nextLimit, exclusions, allowedRelaxations);
    }

    public FashionSearchContext with(
            FashionSearchScope nextScope, String nextRawQuery, String nextKeyword, String nextCategoryCode,
            String nextColor, List<String> nextStyleTags, String nextFitCode, String nextPatternCode,
            List<String> nextSeasonTags, List<String> nextOccasionTags, String nextMaterial, Integer nextLimit,
            FashionSearchExclusions nextExclusions
    ) {
        return new FashionSearchContext(nextScope, nextRawQuery, nextKeyword, nextCategoryCode, nextColor,
                nextStyleTags, nextFitCode, nextPatternCode, nextSeasonTags, nextOccasionTags, nextMaterial,
                nextLimit, nextExclusions, allowedRelaxations);
    }

    public FashionSearchContext with(
            FashionSearchScope nextScope, String nextRawQuery, String nextKeyword, String nextCategoryCode,
            String nextColor, List<String> nextStyleTags, String nextFitCode, String nextPatternCode,
            List<String> nextSeasonTags, List<String> nextOccasionTags, String nextMaterial, Integer nextLimit,
            FashionSearchExclusions nextExclusions, Set<String> nextAllowedRelaxations
    ) {
        return new FashionSearchContext(nextScope, nextRawQuery, nextKeyword, nextCategoryCode, nextColor,
                nextStyleTags, nextFitCode, nextPatternCode, nextSeasonTags, nextOccasionTags, nextMaterial,
                nextLimit, nextExclusions, nextAllowedRelaxations);
    }

    public FashionSearchContext withAllowedRelaxations(Set<String> nextAllowedRelaxations) {
        return new FashionSearchContext(scope, rawQuery, keyword, categoryCode, color, styleTags, fitCode,
                patternCode, seasonTags, occasionTags, material, limit, exclusions, nextAllowedRelaxations);
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }
}
