package com.example.ykdsummer.persistence;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.morningwn.protocol.WeixinMessage;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.boot.DefaultApplicationArguments;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class JdbcILinkInboxDispatcherTest {

    @Test
    void dispatchesClaimedRowsAndPersistsHandlerOutcome() throws Exception {
        JdbcILinkInboxStore store = mock(JdbcILinkInboxStore.class);
        when(store.complete(anyLong(), anyString(), anyString())).thenReturn(true);
        AtomicBoolean delivered = new AtomicBoolean();
        WeixinMessage message = new WeixinMessage(null, 1L, "user", "bot", null,
                System.currentTimeMillis(), null, null, null, null, 1, null, List.of(), "context");
        when(store.claimDue(anyString(), anyString(), any(), any(Duration.class), anyInt()))
                .thenAnswer(invocation -> delivered.compareAndSet(false, true)
                        ? List.of(new JdbcILinkInboxStore.Claimed(9L, message, 1)) : List.of());

        JdbcILinkInboxDispatcher dispatcher = new JdbcILinkInboxDispatcher(store);
        verifyNoInteractions(store);
        dispatcher.run(new DefaultApplicationArguments());
        AutoCloseable registration = dispatcher.register("legacy", claimed -> "ACCEPTED");
        try {
            verify(store, timeout(2_000)).complete(org.mockito.ArgumentMatchers.eq(9L),
                    org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq("ACCEPTED"));
        } finally {
            registration.close();
            dispatcher.close();
        }
    }

    @Test
    void recordsUnknownInsteadOfRetryingWhenProcessingThrows() throws Exception {
        JdbcILinkInboxStore store = mock(JdbcILinkInboxStore.class);
        when(store.complete(anyLong(), anyString(), anyString())).thenReturn(true);
        AtomicBoolean delivered = new AtomicBoolean();
        WeixinMessage message = new WeixinMessage(null, 2L, "user", "bot", null,
                System.currentTimeMillis(), null, null, null, null, 1, null, List.of(), "context");
        when(store.claimDue(anyString(), anyString(), any(), any(Duration.class), anyInt()))
                .thenAnswer(invocation -> delivered.compareAndSet(false, true)
                        ? List.of(new JdbcILinkInboxStore.Claimed(10L, message, 1)) : List.of());

        JdbcILinkInboxDispatcher dispatcher = new JdbcILinkInboxDispatcher(store);
        verifyNoInteractions(store);
        dispatcher.run(new DefaultApplicationArguments());
        AutoCloseable registration = dispatcher.register("managed-1", claimed -> {
            throw new IllegalStateException("send outcome unknown");
        });
        try {
            verify(store, timeout(2_000)).complete(org.mockito.ArgumentMatchers.eq(10L),
                    org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.eq("UNKNOWN"));
        } finally {
            registration.close();
            dispatcher.close();
        }
    }
}
