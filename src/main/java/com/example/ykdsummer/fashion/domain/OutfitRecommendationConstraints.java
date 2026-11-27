package com.example.ykdsummer.fashion.domain;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/** Temporary, turn-scoped hard constraints inherited from the immediately preceding request. */
public record OutfitRecommendationConstraints(
        Set<String> excludedTopColors,
        Set<String> excludedBottomColors,
        Set<String> excludedOuterwearColors
) {
    public OutfitRecommendationConstraints {
        excludedTopColors = normalize(excludedTopColors);
        excludedBottomColors = normalize(excludedBottomColors);
        excludedOuterwearColors = normalize(excludedOuterwearColors);
    }

    public static OutfitRecommendationConstraints empty() {
        return new OutfitRecommendationConstraints(Set.of(), Set.of(), Set.of());
    }

    public boolean allows(WardrobeItem item, String role) {
        if (item == null || role == null) return false;
        Set<String> excluded = switch (role.toUpperCase(Locale.ROOT)) {
            case "TOP" -> excludedTopColors;
            case "BOTTOM" -> excludedBottomColors;
            case "OUTERWEAR" -> excludedOuterwearColors;
            default -> Set.of();
        };
        String color = FashionAttributeNormalizer.token(item.colorPrimary());
        return color.isBlank() || !excluded.contains(color);
    }

    private static Set<String> normalize(Set<String> values) {
        if (values == null || values.isEmpty()) return Set.of();
        Set<String> result = new LinkedHashSet<>();
        for (String value : values) {
            String token = FashionAttributeNormalizer.token(value);
            if (!token.isBlank()) result.add(token);
        }
        return Set.copyOf(result);
    }
}
