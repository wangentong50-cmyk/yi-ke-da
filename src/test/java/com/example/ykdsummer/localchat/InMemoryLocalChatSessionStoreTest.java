package com.example.ykdsummer.localchat;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import org.junit.jupiter.api.Test;

class InMemoryLocalChatSessionStoreTest {

    @Test
    void refreshesSlidingExpiryAndRejectsExpiredGuestSessions() {
        InMemoryLocalChatSessionStore store = new InMemoryLocalChatSessionStore();
        Instant created = Instant.parse("2026-09-28T00:00:00Z");
        Instant firstExpiry = created.plusSeconds(600);
        store.create("hash", "local-web:guest", created, firstExpiry);

        assertThat(store.active("hash", created.plusSeconds(599))).isPresent();
        assertThat(store.touch("hash", created.plusSeconds(300), created.plusSeconds(900))).isTrue();
        assertThat(store.active("hash", created.plusSeconds(899))).get()
                .extracting(LocalChatSessionStore.Session::scopedUserId)
                .isEqualTo("local-web:guest");
        assertThat(store.active("hash", created.plusSeconds(901))).isEmpty();
    }
}
