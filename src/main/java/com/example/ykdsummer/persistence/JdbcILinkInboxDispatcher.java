package com.example.ykdsummer.persistence;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Claims durable iLink inbox rows and runs them outside the SDK polling callback. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcILinkInboxDispatcher implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(JdbcILinkInboxDispatcher.class);
    private static final Duration LEASE = Duration.ofMinutes(10);
    private static final int CLAIM_BATCH_SIZE = 16;

    private final JdbcILinkInboxStore store;
    private volatile JdbcILinkOperationStore operations;
    private volatile long lastOperationReconcileNanos;
    private final Map<String, Registration> registrations = new ConcurrentHashMap<>();
    private final ScheduledExecutorService poller = Executors.newSingleThreadScheduledExecutor(
            namedFactory("ilink-inbox-poller"));
    private final ScheduledExecutorService heartbeats = Executors.newScheduledThreadPool(2,
            namedFactory("ilink-inbox-lease"));
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
            8, 8, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(256),
            namedFactory("ilink-inbox-worker"), new ThreadPoolExecutor.AbortPolicy());

    public JdbcILinkInboxDispatcher(JdbcILinkInboxStore store) {
        this.store = store;
    }

    /** Flyway runs at highest precedence; start database polling immediately after its migrations. */
    @Override
    public void run(ApplicationArguments arguments) {
        poller.scheduleWithFixedDelay(this::pollSafely, 0, 1, TimeUnit.SECONDS);
    }

    @Autowired(required = false)
    void setOperations(JdbcILinkOperationStore operations) {
        this.operations = operations;
    }

    /** Register one active iLink account. Closing the returned handle pauses polling for that account. */
    public AutoCloseable register(String instanceId, Function<JdbcILinkInboxStore.Claimed, String> handler) {
        if (instanceId == null || instanceId.isBlank() || handler == null) {
            throw new IllegalArgumentException("Inbox handler requires an instance ID and processor");
        }
        Registration registration = new Registration(instanceId, handler);
        Registration previous = registrations.putIfAbsent(instanceId, registration);
        if (previous != null) throw new IllegalStateException("Inbox processor already registered for " + instanceId);
        return () -> registrations.remove(instanceId, registration);
    }

    private void pollSafely() {
        reconcileOperationsIfDue();
        for (Registration registration : registrations.values()) {
            try {
                String owner = UUID.randomUUID().toString();
                List<JdbcILinkInboxStore.Claimed> claimed = store.claimDue(
                        registration.instanceId(), owner, Instant.now(), LEASE, CLAIM_BATCH_SIZE);
                for (JdbcILinkInboxStore.Claimed item : claimed) {
                    try {
                        workers.execute(() -> process(registration, item, owner));
                    } catch (RuntimeException rejected) {
                        store.retry(item.id(), owner, Instant.now().plusSeconds(2));
                        log.warn("iLink inbox worker queue is full; released message for retry, instance={}, inboxId={}",
                                registration.instanceId(), item.id());
                    }
                }
            } catch (RuntimeException failure) {
                log.error("Could not claim durable iLink messages, instance={}", registration.instanceId(), failure);
            }
        }
    }

    private void process(Registration registration, JdbcILinkInboxStore.Claimed item, String owner) {
        JdbcILinkOperationStore operationStore = operations;
        if (operationStore != null) {
            try {
                operationStore.start(item.id(), owner, Instant.now());
            } catch (RuntimeException failure) {
                store.complete(item.id(), owner, "UNKNOWN");
                log.error("Could not checkpoint durable iLink workflow; quarantined inbox, instance={}, inboxId={}",
                        registration.instanceId(), item.id(), failure);
                return;
            }
        }
        var heartbeat = heartbeats.scheduleWithFixedDelay(() -> {
            try {
                if (!store.extendLease(item.id(), owner, Instant.now().plus(LEASE))) {
                    log.error("Lost durable iLink inbox lease while processing, instance={}, inboxId={}",
                            registration.instanceId(), item.id());
                }
            } catch (RuntimeException failure) {
                log.error("Could not renew durable iLink inbox lease, instance={}, inboxId={}",
                        registration.instanceId(), item.id(), failure);
            }
        }, 1, 1, TimeUnit.MINUTES);
        String finalStatus;
        try {
            JdbcILinkInboxStore.Claimed batch = store.collectTextBatch(
                    item, Duration.ofSeconds(2), Duration.ofSeconds(15));
            finalStatus = registration.handler().apply(batch);
            if (finalStatus == null) finalStatus = "UNKNOWN";
        } catch (RuntimeException failure) {
            // The handler can include non-idempotent tool or platform calls. Never replay an unknown outcome blindly.
            finalStatus = "UNKNOWN";
            log.error("Durable iLink inbox processing ended with an unknown outcome, instance={}, inboxId={}",
                    registration.instanceId(), item.id(), failure);
        } finally {
            heartbeat.cancel(false);
        }
        try {
            if (!store.complete(item.id(), owner, finalStatus)) {
                log.error("Could not finalize durable iLink inbox row, instance={}, inboxId={}, status={}",
                        registration.instanceId(), item.id(), finalStatus);
                return;
            }
            if (operationStore != null) {
                operationStore.finish(item.id(), owner, finalStatus);
            }
        } catch (RuntimeException failure) {
            // The expired lease is moved to UNKNOWN by the store; a whole-turn retry could duplicate side effects.
            log.error("Could not persist durable iLink inbox result, instance={}, inboxId={}, status={}",
                    registration.instanceId(), item.id(), finalStatus, failure);
        }
    }

    private void reconcileOperationsIfDue() {
        JdbcILinkOperationStore operationStore = operations;
        if (operationStore == null) return;
        long now = System.nanoTime();
        if (now - lastOperationReconcileNanos < TimeUnit.SECONDS.toNanos(30)) return;
        lastOperationReconcileNanos = now;
        try {
            int reconciled = operationStore.reconcileExpired(Instant.now());
            if (reconciled > 0) log.warn("Reconciled expired durable iLink workflow checkpoints, count={}", reconciled);
        } catch (RuntimeException failure) {
            log.error("Could not reconcile durable iLink workflow checkpoints", failure);
        }
    }

    private static ThreadFactory namedFactory(String prefix) {
        AtomicInteger sequence = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + "-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    @PreDestroy
    public void close() {
        registrations.clear();
        poller.shutdownNow();
        heartbeats.shutdownNow();
        workers.shutdownNow();
    }

    private record Registration(String instanceId,
            Function<JdbcILinkInboxStore.Claimed, String> handler) { }
}
