package com.example.ykdsummer.storefront;

/** Typed entry intent: a photo-only own-clothes turn waits for a direction, not another tool loop. */
public final class OwnPhotoRecognitionContext implements AutoCloseable {
    private static final ThreadLocal<Boolean> CURRENT = new ThreadLocal<>();
    private final Boolean previous;
    private OwnPhotoRecognitionContext(boolean enabled) { previous = CURRENT.get(); CURRENT.set(enabled); }
    public static OwnPhotoRecognitionContext open(boolean enabled) { return new OwnPhotoRecognitionContext(enabled); }
    public static boolean awaitingDirection() { return Boolean.TRUE.equals(CURRENT.get()); }
    @Override public void close() { if (previous == null) CURRENT.remove(); else CURRENT.set(previous); }
}
