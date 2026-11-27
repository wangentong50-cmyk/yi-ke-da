package com.example.ykdsummer.fashion.domain;

import java.math.BigDecimal;

public record FashionPreferenceUpdate(
        String dimensionCode,
        String valueCode,
        String polarity,
        BigDecimal weight,
        BigDecimal confidence,
        String source,
        String evidence,
        String scopeType,
        String scopeCode
) {
    public FashionPreferenceUpdate(String dimensionCode, String valueCode, String polarity, BigDecimal weight,
            BigDecimal confidence, String source, String evidence) {
        this(dimensionCode, valueCode, polarity, weight, confidence, source, evidence, null, null);
    }
    public FashionPreferenceUpdate {
        scopeType = FashionPreferenceScope.type(scopeType, source);
        scopeCode = FashionPreferenceScope.key(scopeType, scopeCode);
    }
    public FashionPreferenceUpdate inCategory(String category) {
        return new FashionPreferenceUpdate(dimensionCode, valueCode, polarity, weight, confidence, source,
                evidence, "CATEGORY", category);
    }
}
