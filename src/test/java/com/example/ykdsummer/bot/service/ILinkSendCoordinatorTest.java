package com.example.ykdsummer.bot.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.github.morningwn.exception.ILinkProtocolException;
import org.junit.jupiter.api.Test;

class ILinkSendCoordinatorTest {

    @Test
    void retriesOnlyTransientPrepareFailures() {
        ILinkSendCoordinator coordinator = new ILinkSendCoordinator(0, 0);
        AtomicInteger attempts = new AtomicInteger();

        String result = coordinator.execute("user", "image", () -> {
            if (attempts.incrementAndGet() < 3) {
                throw new IllegalStateException("Business request failed, errmsg=prepare failed");
            }
            return "sent";
        });

        assertThat(result).isEqualTo("sent");
        assertThat(attempts).hasValue(3);
    }

    @Test
    void doesNotRetryPermanentFailures() {
        ILinkSendCoordinator coordinator = new ILinkSendCoordinator(0, 0);
        AtomicInteger attempts = new AtomicInteger();

        assertThatThrownBy(() -> coordinator.execute("user", "image", () -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("invalid context token");
        })).hasMessage("invalid context token");

        assertThat(attempts).hasValue(1);
    }

    @Test
    void durableOutboxAttemptNeverRetriesAnAmbiguousPlatformFailure() {
        ILinkSendCoordinator coordinator = new ILinkSendCoordinator(0, 0);
        AtomicInteger attempts = new AtomicInteger();

        assertThatThrownBy(() -> coordinator.executeOnce("user", "durable-text", () -> {
            attempts.incrementAndGet();
            throw new ILinkProtocolException("CDN upload failed, status=500", null, null, 500);
        })).isInstanceOf(ILinkProtocolException.class);

        assertThat(attempts).hasValue(1);
    }

    @Test
    void retriesTransientCdnServerFailuresButNotClientFailures() {
        ILinkSendCoordinator coordinator = new ILinkSendCoordinator(0, 0);
        AtomicInteger serverAttempts = new AtomicInteger();

        String result = coordinator.execute("user", "image", () -> {
            if (serverAttempts.incrementAndGet() < 3) {
                throw new ILinkProtocolException("CDN upload failed, status=500", null, null, 500);
            }
            return "sent";
        });

        assertThat(result).isEqualTo("sent");
        assertThat(serverAttempts).hasValue(3);

        AtomicInteger clientAttempts = new AtomicInteger();
        assertThatThrownBy(() -> coordinator.execute("user", "image", () -> {
            clientAttempts.incrementAndGet();
            throw new ILinkProtocolException("CDN upload failed, status=400", null, null, 400);
        })).isInstanceOf(ILinkProtocolException.class);
        assertThat(clientAttempts).hasValue(1);
    }

    @Test
    void serializesOperationsForTheSameUser() throws Exception {
        ILinkSendCoordinator coordinator = new ILinkSendCoordinator(0, 0);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch firstEntered = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger maximumInFlight = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();

        Future<?> first = executor.submit(() -> runOperation(coordinator, firstEntered, releaseFirst,
                inFlight, maximumInFlight, failure));
        assertThat(firstEntered.await(2, TimeUnit.SECONDS)).isTrue();
        Future<?> second = executor.submit(() -> runOperation(coordinator, new CountDownLatch(0),
                new CountDownLatch(0), inFlight, maximumInFlight, failure));

        Thread.sleep(100);
        assertThat(maximumInFlight).hasValue(1);
        releaseFirst.countDown();
        first.get(2, TimeUnit.SECONDS);
        second.get(2, TimeUnit.SECONDS);
        executor.shutdownNow();

        assertThat(failure).hasValue(null);
        assertThat(maximumInFlight).hasValue(1);
    }

    private static void runOperation(ILinkSendCoordinator coordinator,
                                     CountDownLatch entered,
                                     CountDownLatch release,
                                     AtomicInteger inFlight,
                                     AtomicInteger maximumInFlight,
                                     AtomicReference<Throwable> failure) {
        try {
            coordinator.execute("same-user", "test", () -> {
                entered.countDown();
                int current = inFlight.incrementAndGet();
                maximumInFlight.accumulateAndGet(current, Math::max);
                try {
                    try {
                        if (!release.await(2, TimeUnit.SECONDS)) {
                            throw new AssertionError("operation release timed out");
                        }
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError("operation interrupted", interrupted);
                    }
                    return null;
                } finally {
                    inFlight.decrementAndGet();
                }
            });
        } catch (Throwable error) {
            failure.compareAndSet(null, error);
        }
    }
}
