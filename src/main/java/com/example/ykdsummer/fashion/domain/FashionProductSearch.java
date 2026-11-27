package com.example.ykdsummer.fashion.domain;

import java.math.BigDecimal;
import java.util.Set;

/** Structured catalog filters used by the Agent. All fields are optional except the bounded result limit. */
public record FashionProductSearch(
        String keyword,
        String categoryCode,
        String color,
        String styleTag,
        String seasonTag,
        String occasionTag,
        String fitCode,
        BigDecimal minPrice,
        BigDecimal maxPrice,
        Integer limit,
        FashionSearchExclusions exclusions,
        Set<String> allowedRelaxations
) {
    public FashionProductSearch {
        exclusions = exclusions == null ? FashionSearchExclusions.empty() : exclusions;
        allowedRelaxations = FashionSearchRelaxations.normalize(allowedRelaxations);
    }

    public FashionProductSearch(
            String keyword, String categoryCode, String color, String styleTag, String seasonTag,
            String occasionTag, String fitCode, BigDecimal minPrice, BigDecimal maxPrice, Integer limit
    ) {
        this(keyword, categoryCode, color, styleTag, seasonTag, occasionTag, fitCode, minPrice, maxPrice, limit,
                FashionSearchExclusions.empty(), Set.of());
    }

    public FashionProductSearch(
            String keyword, String categoryCode, String color, String styleTag, String seasonTag,
            String occasionTag, String fitCode, BigDecimal minPrice, BigDecimal maxPrice, Integer limit,
            FashionSearchExclusions exclusions
    ) {
        this(keyword, categoryCode, color, styleTag, seasonTag, occasionTag, fitCode, minPrice, maxPrice, limit,
                exclusions, Set.of());
    }

    /** Compatibility constructor for callers that do not provide a fit filter. */
    public FashionProductSearch(String keyword, String categoryCode, String color, String styleTag,
            String seasonTag, String occasionTag, BigDecimal minPrice, BigDecimal maxPrice, Integer limit) {
        this(keyword, categoryCode, color, styleTag, seasonTag, occasionTag, null, minPrice, maxPrice, limit,
                FashionSearchExclusions.empty(), Set.of());
    }
}
