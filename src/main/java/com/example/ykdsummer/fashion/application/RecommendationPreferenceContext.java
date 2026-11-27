package com.example.ykdsummer.fashion.application;

/** Server supplied journey scope. Never resolved from a model or a client user id. */
public final class RecommendationPreferenceContext implements AutoCloseable {
    private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();
    private final Scope previous;
    private RecommendationPreferenceContext(String userId, String journeyId) {
        this(userId,journeyId,"");
    }
    private RecommendationPreferenceContext(String userId,String journeyId,String requestId) {
        previous=CURRENT.get(); CURRENT.set(new Scope(userId,journeyId,requestId));
    }
    public static RecommendationPreferenceContext open(String userId, String journeyId) {
        Scope current=CURRENT.get();
        return new RecommendationPreferenceContext(userId,journeyId,current!=null&&current.userId().equals(userId)
            &&current.journeyId().equals(journeyId)?current.requestId():"");
    }
    public static RecommendationPreferenceContext open(String userId,String journeyId,String requestId) {
        return new RecommendationPreferenceContext(userId,journeyId,requestId);
    }
    public static Scope current() { return CURRENT.get(); }
    public static <T> java.util.function.Supplier<T> wrap(java.util.function.Supplier<T> work){
        Scope captured=CURRENT.get();
        var color=EffectiveColorContext.current();
        var visual=VisualRecommendationContext.snapshot();
        var image=com.example.ykdsummer.ai.service.ImageWorkContext.current();
        var evidence=SearchEvidenceContext.current();
        return ()->{try(var restored=restore(captured);var colors=EffectiveColorContext.open(color);var visualScope=VisualRecommendationContext.open(visual);var binding=com.example.ykdsummer.ai.service.ImageWorkContext.restore(image);var source=SearchEvidenceContext.open(evidence)){return work.get();}};
    }
    public static Runnable wrapRunnable(Runnable work){
        Scope captured=CURRENT.get();
        var color=EffectiveColorContext.current();
        var visual=VisualRecommendationContext.snapshot();
        var image=com.example.ykdsummer.ai.service.ImageWorkContext.current();
        var evidence=SearchEvidenceContext.current();
        return ()->{try(var restored=restore(captured);var colors=EffectiveColorContext.open(color);var visualScope=VisualRecommendationContext.open(visual);var binding=com.example.ykdsummer.ai.service.ImageWorkContext.restore(image);var source=SearchEvidenceContext.open(evidence)){work.run();}};
    }
    public static RecommendationPreferenceContext restore(Scope value) {
        return new RecommendationPreferenceContext(value);
    }
    private RecommendationPreferenceContext(Scope value) { previous=CURRENT.get(); if(value==null) CURRENT.remove(); else CURRENT.set(value); }
    public static String journeyFor(String userId) {
        Scope value = CURRENT.get();
        return value != null && value.userId().equals(userId) ? value.journeyId() : "";
    }
    @Override public void close() { if (previous == null) CURRENT.remove(); else CURRENT.set(previous); }
    public record Scope(String userId, String journeyId,String requestId) { }
}
