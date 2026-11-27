package com.example.ykdsummer.ai.memory;

/** A failed durable-write precondition, distinct from unclear user intent or storage failure. */
public final class PreferenceWriteRejectedException extends RuntimeException {
    public enum Reason { TURN_CHANGED, SOURCE_NOT_VERIFIED }
    private final Reason reason;

    public PreferenceWriteRejectedException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() { return reason; }
}
