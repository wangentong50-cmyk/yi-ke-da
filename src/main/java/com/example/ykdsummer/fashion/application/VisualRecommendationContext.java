package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.*;
import java.util.*;
import java.util.function.Predicate;

/** Backend validated current-request constraints, never model-controlled ownership. */
public final class VisualRecommendationContext implements AutoCloseable {
    public record Facts(Map<String,Object> query, com.example.ykdsummer.weather.StoreWeatherPolicy.Snapshot weather,boolean withoutWeather,
            java.util.function.Supplier<com.example.ykdsummer.weather.StoreWeatherPolicy.Snapshot> weatherProvider) {
        public Facts(Map<String,Object> query,com.example.ykdsummer.weather.StoreWeatherPolicy.Snapshot weather,boolean withoutWeather){this(query,weather,withoutWeather,null);}
        public Facts { query=query==null?Map.of():Map.copyOf(query); }
        public com.example.ykdsummer.weather.StoreWeatherPolicy.Snapshot weather(){return weatherProvider==null?weather:weatherProvider.get();}
        public static Facts empty(){return new Facts(Map.of(),null,false);}
    }
    public record State(Set<String> overridden, Predicate<FashionReferenceGarment> gate, String occasion,Facts facts,
            Predicate<FashionReferenceGarment> approximateGate) {
        public State(Set<String> overridden,Predicate<FashionReferenceGarment> gate,String occasion,Facts facts){this(overridden,gate,occasion,facts,gate);}
        public State(Set<String> overridden,Predicate<FashionReferenceGarment> gate,String occasion){this(overridden,gate,occasion,Facts.empty());}
        public State(Set<String> overridden, Predicate<FashionReferenceGarment> gate) { this(overridden,gate,""); }
        public State { overridden = Set.copyOf(overridden); occasion=occasion==null?"":occasion;facts=facts==null?Facts.empty():facts; }
    }
    private static final ThreadLocal<State> CURRENT = new ThreadLocal<>();
    private final State previous;
    private final long taskGeneration=FashionTaskExecution.generation();
    private VisualRecommendationContext(State value) { previous = CURRENT.get(); if(value==null) CURRENT.remove(); else CURRENT.set(value); }
    public static VisualRecommendationContext open(State value) { return new VisualRecommendationContext(value); }
    public static State snapshot() { return CURRENT.get(); }
    public static VisualRecommendationContext constrain(Predicate<FashionReferenceGarment> gate) {
        return constrain(gate,gate);
    }
    public static VisualRecommendationContext constrain(Predicate<FashionReferenceGarment> gate,Predicate<FashionReferenceGarment> approximateGate) {
        State old=CURRENT.get();
        return open(new State(old==null?Set.of():old.overridden(),g->(old==null||old.gate()==null||old.gate().test(g))&&gate.test(g),old==null?"":old.occasion(),old==null?Facts.empty():old.facts(),
            g->(old==null||old.approximateGate()==null||old.approximateGate().test(g))&&approximateGate.test(g)));
    }
    public static String key(FashionUserPreference p) {
        return p.scopeType()+":"+p.scopeCode()+":"+p.dimensionCode()+":"+p.valueCode();
    }
    public static boolean overridden(FashionUserPreference p) {
        var value = CURRENT.get(); return value != null && value.overridden().contains(key(p));
    }
    public static boolean accepts(FashionReferenceGarment c) {
        if(!EffectiveColorContext.accepts(c)){SearchFilterDiagnostics.colorRejected(EffectiveColorContext.effective(),c);return false;}
        var value = CURRENT.get(); return value == null || value.gate() == null || value.gate().test(c);
    }
    public static boolean active() { return CURRENT.get() != null; }
    public static boolean acceptsApproximate(FashionReferenceGarment c){var value=CURRENT.get();return value==null||value.approximateGate()==null||value.approximateGate().test(c);}
    public static String occasion() { return CURRENT.get()==null?"":CURRENT.get().occasion(); }
    public static Facts facts(){return CURRENT.get()==null?Facts.empty():CURRENT.get().facts();}
    public static void replaceSearchSheet(String occasion,Facts facts,Predicate<FashionReferenceGarment> gate,Predicate<FashionReferenceGarment> approximateGate){
        replaceSearchSheet(Set.of(),occasion,facts,gate,approximateGate);
    }
    public static void replaceSearchSheet(Set<String> overrides,String occasion,Facts facts,Predicate<FashionReferenceGarment> gate,Predicate<FashionReferenceGarment> approximateGate){
        CURRENT.set(new State(overrides,gate,occasion,facts,approximateGate));
    }
    @Override public void close() {var restore=previous==null?null:FashionTaskExecution.committedVisual(taskGeneration,previous);if(restore==null)CURRENT.remove();else CURRENT.set(restore);}
}
