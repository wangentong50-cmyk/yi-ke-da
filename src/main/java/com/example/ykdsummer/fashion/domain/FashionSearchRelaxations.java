package com.example.ykdsummer.fashion.domain;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Explicitly user-approved search relaxations.  The allow-list is deliberately
 * small: source, category, material, length and negative constraints are never
 * relaxable through this protocol.
 */
public final class FashionSearchRelaxations {
    public static final String COLOR_TONE = "COLOR_TONE";
    public static final String FIT = "FIT";

    private static final Set<String> SUPPORTED = Set.of(COLOR_TONE, FIT);

    private FashionSearchRelaxations() { }

    public static Set<String> normalize(Collection<String> values) {
        if (values == null || values.isEmpty()) return Set.of();
        Set<String> normalized = new LinkedHashSet<>();
        for (String value : values) {
            if (value == null || value.isBlank()) continue;
            String token = value.strip().toUpperCase(Locale.ROOT);
            if (SUPPORTED.contains(token)) normalized.add(token);
        }
        return Set.copyOf(normalized);
    }

    public static Set<String> merge(Collection<String> first, Collection<String> second) {
        Set<String> merged = new LinkedHashSet<>(normalize(first));
        merged.addAll(normalize(second));
        return Set.copyOf(merged);
    }
}
