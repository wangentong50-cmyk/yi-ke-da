package com.example.ykdsummer.fashion.domain;

import java.util.List;

/** Conflicting hard predicates that require clarification instead of guessing. */
public record FashionQueryConflict(
        FashionQueryPredicate.Attribute attribute,
        List<String> values,
        List<String> evidence,
        String reason
) {
    public FashionQueryConflict {
        if (attribute == null) throw new IllegalArgumentException("conflict attribute is required");
        values = values == null ? List.of() : List.copyOf(values);
        evidence = evidence == null ? List.of() : List.copyOf(evidence);
        reason = reason == null ? "" : reason.strip();
    }
}
