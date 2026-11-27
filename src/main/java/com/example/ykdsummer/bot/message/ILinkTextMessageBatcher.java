package com.example.ykdsummer.bot.message;

import com.example.ykdsummer.ai.orchestration.AgentTurnContext;
import io.github.morningwn.protocol.MessageItem;
import io.github.morningwn.protocol.WeixinMessage;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Coalesces quick inbound messages from one user before reply generation starts. */
public final class ILinkTextMessageBatcher implements AutoCloseable {
    public static final Duration DEFAULT_QUIET_PERIOD = Duration.ofSeconds(2);
    public static final Duration DEFAULT_MEDIA_QUIET_PERIOD = Duration.ofSeconds(5);
    /** Multimodal input gets one bounded collection window; later messages form the next batch. */
    public static final Duration DEFAULT_MAX_WAIT = Duration.ofSeconds(15);

    private final ScheduledExecutorService scheduler;
    private final Duration quietPeriod;
    private final Duration mediaQuietPeriod;
    private final Duration maxWait;
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private volatile boolean closed;

    public ILinkTextMessageBatcher() {
        this(DEFAULT_QUIET_PERIOD, DEFAULT_MEDIA_QUIET_PERIOD, DEFAULT_MAX_WAIT, newScheduler());
    }

    public ILinkTextMessageBatcher(Duration quietPeriod, Duration maxWait) {
        this(quietPeriod, quietPeriod, maxWait, newScheduler());
    }

    ILinkTextMessageBatcher(Duration quietPeriod, Duration maxWait, ScheduledExecutorService scheduler) {
        this(quietPeriod, quietPeriod, maxWait, scheduler);
    }

    ILinkTextMessageBatcher(Duration quietPeriod, Duration mediaQuietPeriod, Duration maxWait,
                            ScheduledExecutorService scheduler) {
        this.quietPeriod = requirePositive(quietPeriod, "quietPeriod");
        this.mediaQuietPeriod = requirePositive(mediaQuietPeriod, "mediaQuietPeriod");
        this.maxWait = requirePositive(maxWait, "maxWait");
        if (this.quietPeriod.compareTo(this.maxWait) > 0) {
            throw new IllegalArgumentException("quietPeriod cannot exceed maxWait");
        }
        if (this.mediaQuietPeriod.compareTo(this.maxWait) > 0) {
            throw new IllegalArgumentException("mediaQuietPeriod cannot exceed maxWait");
        }
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
    }

    /**
     * Adds one message to a user's pending batch. The callback is invoked once after the quiet period,
     * or at the hard deadline measured from the first message.
     */
    public void submit(String userId, WeixinMessage message, List<MessageItem> items,
                       Consumer<Batch> callback) {
        if (closed) return;
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(message, "message");
        Objects.requireNonNull(callback, "callback");
        List<MessageItem> safeItems = items == null ? List.of() : List.copyOf(items);
        while (!closed) {
            Pending state = pending.compute(userId, (ignored, current) ->
                    current == null || current.completed ? new Pending() : current);
            synchronized (state) {
                if (closed) {
                    pending.remove(userId, state);
                    return;
                }
                if (state.completed) continue;
                if (state.messages.isEmpty()) state.batchId++;
                long batchId = state.batchId;
                state.messages.add(new Entry(message, safeItems));
                state.containsMedia |= containsMedia(safeItems);
                state.callback = callback;
                state.generation++;
                long generation = state.generation;
                if (state.quietFuture != null) state.quietFuture.cancel(false);
                if (state.maxFuture == null) {
                    state.maxFuture = scheduler.schedule(
                            () -> flush(userId, state, batchId, -1),
                            maxWait.toMillis(), TimeUnit.MILLISECONDS);
                }
                Duration effectiveQuietPeriod = state.containsMedia ? mediaQuietPeriod : quietPeriod;
                state.quietFuture = scheduler.schedule(
                        () -> flush(userId, state, batchId, generation),
                        effectiveQuietPeriod.toMillis(), TimeUnit.MILLISECONDS);
                return;
            }
        }
    }

    /** Cancels a pending user batch, for example when its managed runner is stopped. */
    public void discard(String userId) {
        if (userId == null) return;
        Pending state = pending.remove(userId);
        if (state == null) return;
        synchronized (state) {
            state.completed = true;
            cancel(state);
        }
    }

    /** Cancels all pending users whose scoped id belongs to one managed instance. */
    public void discardPrefix(String prefix) {
        if (prefix == null || prefix.isBlank()) return;
        pending.keySet().stream()
                .filter(key -> key.startsWith(prefix))
                .toList()
                .forEach(this::discard);
    }

    /** Immediately submits a pending batch so a later media or command message cannot overtake it. */
    public void flushNow(String userId) {
        if (userId == null) return;
        Pending state = pending.get(userId);
        if (state != null) flush(userId, state, state.batchId, -1);
    }

    int pendingUsers() {
        return pending.size();
    }

    private void flush(String userId, Pending state, long batchId, long quietGeneration) {
        Batch batch;
        Consumer<Batch> callback;
        synchronized (state) {
            if (state.completed || state.batchId != batchId || state.messages.isEmpty()
                    || (quietGeneration >= 0 && state.generation != quietGeneration)) return;
            state.completed = true;
            cancel(state);
            batch = combine(state.messages, state.traceBatchId, state.startedAt);
            callback = state.callback;
        }
        pending.remove(userId, state);
        if (callback != null) callback.accept(batch);
    }

    private static Batch combine(List<Entry> entries, String traceBatchId, Instant startedAt) {
        Entry last = entries.get(entries.size() - 1);
        List<MessageItem> combinedItems = new ArrayList<>();
        for (Entry entry : entries) combinedItems.addAll(entry.items());
        return new Batch(last.message(), List.copyOf(combinedItems), entries.size(), traceBatchId, startedAt);
    }

    private static void cancel(Pending state) {
        if (state.quietFuture != null) state.quietFuture.cancel(false);
        if (state.maxFuture != null) state.maxFuture.cancel(false);
        state.quietFuture = null;
        state.maxFuture = null;
    }

    private static boolean containsMedia(List<MessageItem> items) {
        for (MessageItem item : items) {
            if (item == null) continue;
            ILinkMessageType type = ILinkMessageType.fromItem(item);
            if (type == ILinkMessageType.IMAGE || type == ILinkMessageType.FILE
                    || type == ILinkMessageType.VIDEO || type == ILinkMessageType.VOICE) return true;
        }
        return false;
    }

    private static Duration requirePositive(Duration value, String name) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return value;
    }

    private static ScheduledExecutorService newScheduler() {
        AtomicInteger sequence = new AtomicInteger();
        ThreadFactory factory = runnable -> {
            Thread thread = new Thread(runnable, "ilink-text-batcher-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        return Executors.newScheduledThreadPool(1, factory);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        pending.keySet().forEach(this::discard);
        scheduler.shutdownNow();
    }

    public record Batch(
            WeixinMessage message,
            List<MessageItem> items,
            int messageCount,
            String batchId,
            Instant startedAt
    ) {
        public Batch {
            items = items == null ? List.of() : List.copyOf(items);
            if (batchId == null || batchId.isBlank()) batchId = AgentTurnContext.newBatchId();
            if (startedAt == null) startedAt = Instant.now();
        }
    }

    private record Entry(WeixinMessage message, List<MessageItem> items) {
    }

    private static final class Pending {
        private final String traceBatchId = AgentTurnContext.newBatchId();
        private final Instant startedAt = Instant.now();
        private final List<Entry> messages = new ArrayList<>();
        private long generation;
        private long batchId;
        private boolean containsMedia;
        private volatile boolean completed;
        private ScheduledFuture<?> quietFuture;
        private ScheduledFuture<?> maxFuture;
        private Consumer<Batch> callback;
    }
}
