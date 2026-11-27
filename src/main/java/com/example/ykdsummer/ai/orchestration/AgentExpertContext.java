package com.example.ykdsummer.ai.orchestration;

/** A validated request intent, scoped to the current gateway invocation, never to the account. */
public final class AgentExpertContext {
    private static final ThreadLocal<AgentExpertContract.Intent> CURRENT = new ThreadLocal<>();
    private AgentExpertContext() { }
    public static AgentExpertContract.Intent current() { return CURRENT.get(); }
    public static void set(AgentExpertContract.Intent intent) { if (intent == null) CURRENT.remove(); else CURRENT.set(intent); }
    public static void clear() { CURRENT.remove(); }
    public static Scope suspend(){var prior=current();clear();return new Scope(prior);}
    public static final class Scope implements AutoCloseable {
        private final AgentExpertContract.Intent prior; private boolean closed;
        private Scope(AgentExpertContract.Intent prior){this.prior=prior;}
        public void close(){if(!closed){closed=true;set(prior);}}
    }
}
