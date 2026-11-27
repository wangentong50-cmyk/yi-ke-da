package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import java.time.Instant;
import java.util.List;

/** JSON-safe evaluation row; it deliberately omits user ids and image bytes. */
public record FashionSearchFeedbackSnapshot(
        Instant occurredAt,
        String outcome,
        String correction,
        FashionSearchScope scope,
        String rawQuery,
        String categoryCode,
        String color,
        List<String> excludedCategoryCodes,
        List<String> excludedColors,
        List<String> excludedMaterials
) {
    public FashionSearchFeedbackSnapshot {
        occurredAt = occurredAt == null ? Instant.now() : occurredAt;
        outcome = outcome == null ? "" : outcome;
        correction = correction == null ? "" : correction;
        scope = scope == null ? FashionSearchScope.AMBIGUOUS : scope;
        rawQuery = rawQuery == null ? "" : rawQuery;
        categoryCode = categoryCode == null ? "" : categoryCode;
        color = color == null ? "" : color;
        excludedCategoryCodes = excludedCategoryCodes == null ? List.of() : List.copyOf(excludedCategoryCodes);
        excludedColors = excludedColors == null ? List.of() : List.copyOf(excludedColors);
        excludedMaterials = excludedMaterials == null ? List.of() : List.copyOf(excludedMaterials);
    }
}
