package com.example.ykdsummer.fashion.application;

import java.time.Instant;

/** A bounded feedback event tied to the query context that produced the result. */
public record FashionSearchFeedbackEvent(
        Instant occurredAt,
        String outcome,
        String correction,
        FashionSearchContext context
) {
    public FashionSearchFeedbackEvent {
        occurredAt = occurredAt == null ? Instant.now() : occurredAt;
        outcome = outcome == null ? "" : outcome.strip().toUpperCase(java.util.Locale.ROOT);
        correction = correction == null ? "" : correction.replace('\u0000', ' ').strip();
    }
}
