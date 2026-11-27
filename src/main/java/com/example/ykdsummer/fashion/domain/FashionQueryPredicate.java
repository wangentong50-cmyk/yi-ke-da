package com.example.ykdsummer.fashion.domain;

/** One normalized query fact with explicit polarity, strength, and source evidence. */
public record FashionQueryPredicate(
        Attribute attribute,
        Polarity polarity,
        String value,
        Strength strength,
        String evidence
) {
    public FashionQueryPredicate {
        if (attribute == null) throw new IllegalArgumentException("predicate attribute is required");
        polarity = polarity == null ? Polarity.INCLUDE : polarity;
        value = FashionAttributeNormalizer.token(value);
        if (value.isBlank()) throw new IllegalArgumentException("predicate value is required");
        strength = strength == null ? Strength.HARD : strength;
        evidence = evidence == null ? "" : evidence.strip();
    }

    public String summary() {
        return attribute.name() + " " + polarity.name() + " " + value + " " + strength.name()
                + (evidence.isBlank() ? "" : " [" + evidence + "]");
    }

    public enum Attribute {
        CATEGORY, COLOR, STYLE, FIT, PATTERN, SILHOUETTE, LENGTH, MATERIAL,
        SLEEVE, COLLAR, CLOSURE, LEG_SHAPE, THICKNESS, BREATHABILITY
    }

    public enum Polarity { INCLUDE, EXCLUDE }

    public enum Strength { HARD, SOFT, SOFT_FAMILY }
}
