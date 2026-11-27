package com.example.ykdsummer.ai.orchestration;

import java.util.Optional;

/** Scoped holder with restore-on-close semantics so nested deterministic/tool paths do not leak context. */
public final class AgentTurnContextHolder {
    private static final ThreadLocal<AgentTurnContext> CURRENT = new ThreadLocal<>();

    private AgentTurnContextHolder() { }

    public static Scope open(AgentTurnContext context) {
        AgentTurnContext previous = CURRENT.get();
        CURRENT.set(context);
        return new Scope(previous);
    }

    public static Scope ensure(String scopedUserId, String channel) {
        AgentTurnContext existing = CURRENT.get();
        if (existing != null) return new Scope(existing, false);
        return open(AgentTurnContext.create(
                scopedUserId, AgentTurnContext.newBatchId(), 1, channel, null));
    }

    public static Optional<AgentTurnContext> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    public static void transition(AgentTurnContext.Phase phase) {
        AgentTurnContext context = CURRENT.get();
        if (context != null) context.observe(phase);
    }

    public static final class Scope implements AutoCloseable {
        private final AgentTurnContext previous;
        private final boolean installed;
        private boolean closed;

        private Scope(AgentTurnContext previous) {
            this(previous, true);
        }

        private Scope(AgentTurnContext previous, boolean installed) {
            this.previous = previous;
            this.installed = installed;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (!installed) return;
            if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
        }
    }
}
