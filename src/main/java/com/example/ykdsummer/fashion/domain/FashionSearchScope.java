package com.example.ykdsummer.fashion.domain;

/** Explicit data boundary for fashion retrieval. A search must never silently change its source. */
public enum FashionSearchScope {
    PERSONAL_WARDROBE("PERSONAL_WARDROBE"),
    EXTERNAL_CANDIDATE("EXTERNAL_CANDIDATE"),
    PUBLIC_REFERENCE("PUBLIC_REFERENCE"),
    AMBIGUOUS("AMBIGUOUS");

    private final String code;

    FashionSearchScope(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static FashionSearchScope parse(String value) {
        if (value == null || value.isBlank()) return AMBIGUOUS;
        for (FashionSearchScope scope : values()) {
            if (scope.code.equalsIgnoreCase(value.strip()) || scope.name().equalsIgnoreCase(value.strip())) {
                return scope;
            }
        }
        return AMBIGUOUS;
    }
}
