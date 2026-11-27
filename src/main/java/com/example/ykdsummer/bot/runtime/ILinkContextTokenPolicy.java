package com.example.ykdsummer.bot.runtime;

import com.example.ykdsummer.bot.config.ILinkProperties;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Applies a conservative age bound before an opaque iLink context is used for a send. */
@Component
public final class ILinkContextTokenPolicy {
    private static final Duration FUTURE_CLOCK_SKEW = Duration.ofMinutes(5);

    private final Duration maximumAge;

    @Autowired
    public ILinkContextTokenPolicy(ILinkProperties properties) {
        this(properties == null ? Duration.ofHours(1) : properties.getContextTokenMaxAge());
    }

    public ILinkContextTokenPolicy(Duration maximumAge) {
        if (maximumAge == null || maximumAge.isZero() || maximumAge.isNegative()) {
            throw new IllegalArgumentException("maximumAge must be positive");
        }
        this.maximumAge = maximumAge;
    }

    public boolean isFresh(Instant observedAt, Instant now) {
        if (observedAt == null || now == null || observedAt.isAfter(now.plus(FUTURE_CLOCK_SKEW))) return false;
        return !observedAt.plus(maximumAge).isBefore(now);
    }

    public Duration maximumAge() { return maximumAge; }
}
