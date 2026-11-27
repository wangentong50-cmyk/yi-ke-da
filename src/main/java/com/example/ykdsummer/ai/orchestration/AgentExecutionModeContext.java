package com.example.ykdsummer.ai.orchestration;

/**
 * Request-scoped execution mode propagated into delegated worker threads.
 * Shadow mode is an execution policy, not a report flag: common tool dispatch
 * can reject side effects before a business callback is invoked.
 */
public final class AgentExecutionModeContext {
    public enum Mode { LIVE, SHADOW_READ_ONLY }

    private static final ThreadLocal<Mode> CURRENT = ThreadLocal.withInitial(() -> Mode.LIVE);

    private AgentExecutionModeContext() { }

    public static Mode current() {
        return CURRENT.get();
    }

    public static boolean shadowReadOnly() {
        return current() == Mode.SHADOW_READ_ONLY;
    }

    public static Scope open(Mode mode) {
        Mode previous = CURRENT.get();
        CURRENT.set(mode == null ? Mode.LIVE : mode);
        return new Scope(previous);
    }

    public static Scope openShadow() {
        return open(Mode.SHADOW_READ_ONLY);
    }

    public static final class Scope implements AutoCloseable {
        private final Mode previous;
        private boolean closed;

        private Scope(Mode previous) {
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
