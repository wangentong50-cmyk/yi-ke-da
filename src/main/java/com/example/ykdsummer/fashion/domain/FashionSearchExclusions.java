package com.example.ykdsummer.fashion.domain;

import java.util.Set;

/** Explicit negative constraints kept separate from positive search conditions. */
public record FashionSearchExclusions(
        Set<String> categoryCodes,
        Set<String> colors,
        Set<String> materials,
        Set<String> patterns,
        Set<String> sleeveCodes,
        Set<String> collarCodes,
        Set<String> closureCodes,
        Set<String> legShapeCodes
) {
    public FashionSearchExclusions {
        categoryCodes = normalize(categoryCodes);
        colors = normalize(colors);
        materials = normalize(materials);
        patterns = normalize(patterns);
        sleeveCodes = normalize(sleeveCodes);
        collarCodes = normalize(collarCodes);
        closureCodes = normalize(closureCodes);
        legShapeCodes = normalize(legShapeCodes);
    }

    public FashionSearchExclusions(Set<String> categoryCodes, Set<String> colors, Set<String> materials) {
        this(categoryCodes, colors, materials, Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
    }

    public static FashionSearchExclusions empty() {
        return new FashionSearchExclusions(Set.of(), Set.of(), Set.of());
    }

    public boolean isEmpty() {
        return categoryCodes.isEmpty() && colors.isEmpty() && materials.isEmpty() && patterns.isEmpty()
                && sleeveCodes.isEmpty() && collarCodes.isEmpty() && closureCodes.isEmpty()
                && legShapeCodes.isEmpty();
    }

    public FashionSearchExclusions merge(FashionSearchExclusions other) {
        if (other == null || other.isEmpty()) return this;
        java.util.Set<String> categories = new java.util.LinkedHashSet<>(categoryCodes);
        categories.addAll(other.categoryCodes());
        java.util.Set<String> nextColors = new java.util.LinkedHashSet<>(colors);
        nextColors.addAll(other.colors());
        java.util.Set<String> nextMaterials = new java.util.LinkedHashSet<>(materials);
        nextMaterials.addAll(other.materials());
        return new FashionSearchExclusions(categories, nextColors, nextMaterials,
                union(patterns, other.patterns()), union(sleeveCodes, other.sleeveCodes()),
                union(collarCodes, other.collarCodes()), union(closureCodes, other.closureCodes()),
                union(legShapeCodes, other.legShapeCodes()));
    }

    private static Set<String> union(Set<String> left, Set<String> right) {
        java.util.Set<String> values = new java.util.LinkedHashSet<>(left);
        values.addAll(right);
        return values;
    }

    private static Set<String> normalize(Set<String> values) {
        return FashionAttributeNormalizer.tokens(values);
    }
}
