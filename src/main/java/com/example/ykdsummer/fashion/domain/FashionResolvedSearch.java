package com.example.ykdsummer.fashion.domain;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Deterministic search interpretation applied before semantic retrieval. */
public record FashionResolvedSearch(WardrobeSearchCriteria criteria, boolean broadCategory,
        boolean primaryColorOnly, FashionSearchScope sourceScope, Set<String> hardConstraints,
        Set<String> relaxableConstraints, List<FashionQueryConflict> conflicts) {
    public FashionResolvedSearch(WardrobeSearchCriteria criteria, boolean broadCategory,
            boolean primaryColorOnly) {
        this(criteria, broadCategory, primaryColorOnly, FashionSearchScope.AMBIGUOUS, Set.of(), Set.of(), List.of());
    }

    public FashionResolvedSearch(WardrobeSearchCriteria criteria, boolean broadCategory,
            boolean primaryColorOnly, FashionSearchScope sourceScope, Set<String> hardConstraints,
            Set<String> relaxableConstraints) {
        this(criteria, broadCategory, primaryColorOnly, sourceScope, hardConstraints, relaxableConstraints, List.of());
    }

    public FashionResolvedSearch {
        if (criteria == null) {
            throw new IllegalArgumentException("resolved search criteria must not be null");
        }
        sourceScope = sourceScope == null ? FashionSearchScope.AMBIGUOUS : sourceScope;
        hardConstraints = immutableTokens(hardConstraints);
        relaxableConstraints = immutableTokens(relaxableConstraints);
        conflicts = conflicts == null ? List.of() : List.copyOf(conflicts);
    }

    public boolean matches(FashionReferenceGarment garment) {
        if (requiresClarification() || !criteria.matchesHard(garment)) return false;
        return !primaryColorOnly || criteria.color().isBlank()
                || WardrobeSearchCriteria.colorMatches(criteria.color(), garment.colorPrimary(),
                Set.of("GRAY_WHITE","BLACK_GRAY","BLACK_WHITE","BLUE_WHITE").contains(criteria.color())?garment.secondaryColors():List.of());
    }

    public boolean hasHardConstraint(String name) {
        return hardConstraints.contains(FashionAttributeNormalizer.token(name));
    }

    public boolean canRelax(String name) {
        return relaxableConstraints.contains(FashionAttributeNormalizer.token(name));
    }

    public boolean requiresClarification() { return !conflicts.isEmpty(); }

    private static Set<String> immutableTokens(Set<String> values) {
        if (values == null || values.isEmpty()) return Set.of();
        Set<String> normalized = new LinkedHashSet<>();
        for (String value : values) {
            String token = FashionAttributeNormalizer.token(value);
            if (!token.isBlank()) normalized.add(token);
        }
        return Set.copyOf(normalized);
    }
}
