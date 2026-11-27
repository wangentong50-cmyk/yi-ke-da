package com.example.ykdsummer.ai.orchestration;

/** Trusted, request-scoped workflow intent supplied by the server-side storefront state machine. */
public final class CurrentAgentWorkflowIntent {
    public static final String TRY_ON_SELECTED_OUTFIT = "TRY_ON_SELECTED_OUTFIT";
    public static final String TRY_ON_TEMPORARY_OUTFIT = "TRY_ON_TEMPORARY_OUTFIT";

    private static final ThreadLocal<Context> CURRENT = new ThreadLocal<>();

    private CurrentAgentWorkflowIntent() { }

    public static Scope open(String action, String sourceRequestId) {
        Context previous = CURRENT.get();
        Context context = new Context(normalize(action), sourceRequestId == null ? "" : sourceRequestId.strip());
        CURRENT.set(context);
        return new Scope() {
            @Override public boolean tryOnSubmitted() { return context.tryOnSubmitted; }
            @Override public void close() {
                if (previous == null) CURRENT.remove();
                else CURRENT.set(previous);
            }
        };
    }

    public static boolean isTryOnSelectedOutfit() {
        return CURRENT.get() != null && TRY_ON_SELECTED_OUTFIT.equals(CURRENT.get().action);
    }

    public static boolean isTryOnTemporaryOutfit() {
        return CURRENT.get() != null && TRY_ON_TEMPORARY_OUTFIT.equals(CURRENT.get().action);
    }

    public static boolean isTryOnWorkflow() {
        return isTryOnSelectedOutfit() || isTryOnTemporaryOutfit();
    }

    public static String sourceRequestId() {
        Context current = CURRENT.get();
        return current == null ? "" : current.sourceRequestId;
    }

    /** Set only after backend consent, ownership, framing and activation have succeeded. */
    public static void bindValidatedPerson(String user,String asset,int version,String hash) {
        var current=CURRENT.get();
        if(current==null||!isTryOnWorkflow()||user==null||asset==null||version<1||hash==null||!hash.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Invalid validated person binding");
        current.person=new ValidatedPerson(user,asset,version,hash);
    }
    public static ValidatedPerson validatedPerson(){var current=CURRENT.get();return current==null?null:current.person;}
    public record ValidatedPerson(String user,String asset,int version,String hash) { }

    public static boolean isSource(String sourceRequestId) {
        Context current = CURRENT.get();
        return current != null && current.sourceRequestId.equals(sourceRequestId == null ? "" : sourceRequestId.strip());
    }

    public static void markTryOnSubmitted() {
        Context current = CURRENT.get();
        if (current != null && (TRY_ON_SELECTED_OUTFIT.equals(current.action)
                || TRY_ON_TEMPORARY_OUTFIT.equals(current.action))) current.tryOnSubmitted = true;
    }

    private static String normalize(String action) {
        return action == null ? "" : action.strip().toUpperCase(java.util.Locale.ROOT);
    }

    private static final class Context {
        private final String action;
        private final String sourceRequestId;
        private volatile boolean tryOnSubmitted;
        private ValidatedPerson person;

        private Context(String action, String sourceRequestId) {
            this.action = action;
            this.sourceRequestId = sourceRequestId;
        }
    }

    public interface Scope extends AutoCloseable {
        boolean tryOnSubmitted();
        @Override void close();
    }
}
