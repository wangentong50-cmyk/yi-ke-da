package com.example.ykdsummer.bot.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class ILinkContextTokenPolicyTest {
    private final ILinkContextTokenPolicy policy = new ILinkContextTokenPolicy(Duration.ofHours(1));

    @Test
    void acceptsFreshContextAndRejectsExpiredOrUntrustworthyTimestamps() {
        Instant now = Instant.parse("2026-09-26T12:00:00Z");

        assertThat(policy.isFresh(now.minus(Duration.ofMinutes(59)), now)).isTrue();
        assertThat(policy.isFresh(now.minus(Duration.ofHours(1)).minusMillis(1), now)).isFalse();
        assertThat(policy.isFresh(null, now)).isFalse();
        assertThat(policy.isFresh(now.plus(Duration.ofMinutes(6)), now)).isFalse();
    }
}
