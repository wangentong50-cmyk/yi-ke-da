package com.example.ykdsummer.bot.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class ILinkReplyContextStoreTest {
    @Test
    void refusesToReturnAnExpiredCachedContext() {
        ILinkReplyContextStore contexts = new ILinkReplyContextStore();
        contexts.remember("user-1", "opaque-token", Instant.now().minus(Duration.ofHours(2)));

        assertThat(contexts.findSnapshot("user-1")).isEmpty();
    }

    @Test
    void retainsFreshContextAndItsObservedTime() {
        ILinkReplyContextStore contexts = new ILinkReplyContextStore();
        Instant observedAt = Instant.now().minus(Duration.ofMinutes(3));
        contexts.remember("user-1", "opaque-token", observedAt);

        assertThat(contexts.findSnapshot("user-1"))
                .get().satisfies(snapshot -> {
                    assertThat(snapshot.contextToken()).isEqualTo("opaque-token");
                    assertThat(snapshot.observedAt()).isEqualTo(observedAt);
                });
    }
}
