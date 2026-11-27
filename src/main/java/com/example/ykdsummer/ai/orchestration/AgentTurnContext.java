package com.example.ykdsummer.ai.orchestration;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/** Immutable correlation context for one generation of one inbound message batch. */
public record AgentTurnContext(
        String traceId,
        String batchId,
        long generation,
        String channel,
        String userHash,
        Instant startedAt,
        Consumer<Phase> phaseObserver
) {
    public AgentTurnContext {
        if (traceId == null || traceId.isBlank()) throw new IllegalArgumentException("traceId is required");
        if (batchId == null || batchId.isBlank()) throw new IllegalArgumentException("batchId is required");
        if (generation < 1) throw new IllegalArgumentException("generation must be positive");
        channel = channel == null || channel.isBlank() ? "unknown" : channel;
        userHash = userHash == null || userHash.isBlank() ? "unknown" : userHash;
        startedAt = Objects.requireNonNullElseGet(startedAt, Instant::now);
        phaseObserver = phaseObserver == null ? ignored -> { } : phaseObserver;
    }

    public static AgentTurnContext create(
            String scopedUserId,
            String batchId,
            long generation,
            String channel,
            Consumer<Phase> phaseObserver
    ) {
        return new AgentTurnContext(
                UUID.randomUUID().toString(),
                batchId == null || batchId.isBlank() ? newBatchId() : batchId,
                Math.max(1, generation),
                channel,
                anonymize(scopedUserId),
                Instant.now(),
                phaseObserver);
    }

    public static String newBatchId() {
        return "batch-" + UUID.randomUUID();
    }

    public void observe(Phase phase) {
        phaseObserver.accept(Objects.requireNonNull(phase, "phase"));
    }

    /** Never returns the raw external/scoped user identifier. */
    static String anonymize(String value) {
        if (value == null || value.isBlank()) return "unknown";
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 6);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    public enum Phase {
        RECEIVING_BATCH,
        QUEUED,
        PLANNING,
        TOOL_EXECUTING,
        WAITING_ASYNC_TASK,
        RESPONDING,
        COMPLETED,
        INTERRUPTED,
        FAILED
    }
}
