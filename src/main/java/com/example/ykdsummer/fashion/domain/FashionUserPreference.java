package com.example.ykdsummer.fashion.domain;

import java.math.BigDecimal;
import java.time.Instant;

/** Current normalized preference used by ranking; raw search feedback is kept separately and expires sooner. */
public record FashionUserPreference(
        long appUserId,
        String dimensionCode,
        String valueCode,
        String polarity,
        BigDecimal weight,
        BigDecimal confidence,
        String source,
        String lastEvidence,
        Instant createdAt,
        Instant updatedAt,
        String scopeType,
        String scopeCode,
        long preferenceId
) {
    public FashionUserPreference(long appUserId, String dimensionCode, String valueCode, String polarity,
            BigDecimal weight, BigDecimal confidence, String source, String lastEvidence,
            Instant createdAt, Instant updatedAt) {
        this(appUserId, dimensionCode, valueCode, polarity, weight, confidence, source, lastEvidence,
                createdAt, updatedAt, null, null, 0);
    }
    public FashionUserPreference {
        scopeType = FashionPreferenceScope.type(scopeType, source);
        scopeCode = FashionPreferenceScope.key(scopeType, scopeCode);
    }
}
