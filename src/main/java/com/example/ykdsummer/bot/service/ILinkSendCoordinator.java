package com.example.ykdsummer.bot.service;

import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import io.github.morningwn.exception.ILinkProtocolException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Serializes outbound iLink messages per recipient and retries transient upload/protocol failures. */
public final class ILinkSendCoordinator {
    private static final Logger log = LoggerFactory.getLogger(ILinkSendCoordinator.class);
    private static final int LOCK_STRIPES = 32;
    private static final int MAX_ATTEMPTS = 3;
    private static final long DEFAULT_FIRST_RETRY_DELAY_MS = 350L;
    private static final long DEFAULT_SECOND_RETRY_DELAY_MS = 800L;

    private final ReentrantLock[] locks;
    private final long firstRetryDelayMs;
    private final long secondRetryDelayMs;

    public ILinkSendCoordinator() {
        this(DEFAULT_FIRST_RETRY_DELAY_MS, DEFAULT_SECOND_RETRY_DELAY_MS);
    }

    ILinkSendCoordinator(long firstRetryDelayMs, long secondRetryDelayMs) {
        this.firstRetryDelayMs = Math.max(0L, firstRetryDelayMs);
        this.secondRetryDelayMs = Math.max(0L, secondRetryDelayMs);
        this.locks = new ReentrantLock[LOCK_STRIPES];
        for (int i = 0; i < locks.length; i++) {
            locks[i] = new ReentrantLock();
        }
    }

    public <T> T execute(String userId, String operation, Supplier<T> action) {
        Objects.requireNonNull(action, "action cannot be null");
        ReentrantLock lock = locks[Math.floorMod(Objects.hashCode(userId), locks.length)];
        lock.lock();
        try {
            for (int attempt = 1; ; attempt++) {
                try {
                    return action.get();
                } catch (RuntimeException failure) {
                    if (attempt >= MAX_ATTEMPTS || !isTransientFailure(failure)) {
                        throw failure;
                    }
                    long delayMs = attempt == 1 ? firstRetryDelayMs : secondRetryDelayMs;
                    log.warn("Transient iLink send failure, retrying operation={}, userHash={}, attempt={}/{}",
                            safe(operation), Integer.toHexString(Objects.hashCode(userId)),
                            attempt + 1, MAX_ATTEMPTS);
                    pause(delayMs);
                }
            }
        } finally {
            lock.unlock();
        }
    }

    /** Serializes one durable outbox attempt without retrying an outcome that may be ambiguous. */
    public <T> T executeOnce(String userId, String operation, Supplier<T> action) {
        Objects.requireNonNull(action, "action cannot be null");
        ReentrantLock lock = locks[Math.floorMod(Objects.hashCode(userId), locks.length)];
        lock.lock();
        try {
            return action.get();
        } catch (RuntimeException failure) {
            log.warn("Durable iLink send attempt failed, operation={}, userHash={}, causeType={}",
                    safe(operation), Integer.toHexString(Objects.hashCode(userId)),
                    failure.getClass().getSimpleName());
            throw failure;
        } finally {
            lock.unlock();
        }
    }

    public void executeOnce(String userId, String operation, Runnable action) {
        executeOnce(userId, operation, () -> {
            action.run();
            return null;
        });
    }

    public void execute(String userId, String operation, Runnable action) {
        execute(userId, operation, () -> {
            action.run();
            return null;
        });
    }

    static boolean isTransientFailure(Throwable failure) {
        if (isTransientCdnFailure(failure)) {
            return true;
        }
        Throwable current = failure;
        while (current != null) {
            String message = current.getMessage();
            if (message != null && message.toLowerCase(java.util.Locale.ROOT).contains("prepare failed")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static boolean isTransientCdnFailure(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            if (current instanceof ILinkProtocolException protocol
                    && protocol.getHttpStatus() >= 500
                    && protocol.getHttpStatus() < 600) {
                String message = protocol.getMessage();
                return message != null
                        && message.toLowerCase(java.util.Locale.ROOT).contains("cdn upload failed");
            }
            current = current.getCause();
        }
        return false;
    }

    private static void pause(long delayMs) {
        if (delayMs <= 0L) return;
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while retrying iLink send", interrupted);
        }
    }

    private static String safe(String value) {
        return value == null || value.isBlank() ? "unknown" : value;
    }
}
