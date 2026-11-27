package com.example.ykdsummer.ai.orchestration;

import java.util.Optional;

/** Thread-scoped bridge for the authoritative conversation memory version. */
public final class AgentMemoryVersionContext {
    private static final ThreadLocal<Version> CURRENT = new ThreadLocal<>();

    private AgentMemoryVersionContext() { }

    public static Scope open(String userId, long memoryEpoch, long summaryRevision) {
        Version previous = CURRENT.get();
        CURRENT.set(new Version(userId, memoryEpoch, summaryRevision));
        return new Scope(previous);
    }

    public static Optional<Version> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    public record Version(String userId, long memoryEpoch, long summaryRevision) {
        public Version {
            userId = userId == null ? "" : userId.strip();
            memoryEpoch = Math.max(0L, memoryEpoch);
            summaryRevision = Math.max(0L, summaryRevision);
        }
    }

    public static final class Scope implements AutoCloseable {
        private final Version previous;
        private boolean closed;

        private Scope(Version previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
        }
    }
}
