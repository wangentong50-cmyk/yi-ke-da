package com.example.ykdsummer.ai.memory;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Platform delivery identity, not the business operation_id. User ownership remains a separate SQL key. */
public final class ConversationInputIdentity {
    private static final ThreadLocal<String> EVENT = new ThreadLocal<>();
    private ConversationInputIdentity() { }
    public static Scope open(String eventId) {
        String previous = EVENT.get();
        if (eventId == null || eventId.isBlank()) EVENT.remove(); else EVENT.set(eventId);
        return new Scope(previous);
    }
    static String turnKey() {
        String event = EVENT.get();
        return event == null ? UUID.randomUUID().toString()
                : UUID.nameUUIDFromBytes(("ilink:" + event).getBytes(StandardCharsets.UTF_8)).toString();
    }
    public static final class Scope implements AutoCloseable {
        private final String previous;
        private boolean closed;
        private Scope(String previous) { this.previous = previous; }
        @Override public void close() {
            if (closed) return;
            closed = true;
            if (previous == null) EVENT.remove(); else EVENT.set(previous);
        }
    }
}
