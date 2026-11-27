package com.example.ykdsummer.fashion.domain;

import com.example.ykdsummer.ai.orchestration.PipelineDiagnostics;
import com.example.ykdsummer.fashion.application.EffectiveColorPolicy;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;

/** Confirmed execution input. History and model drafts cannot mutate a committed revision. */
public record FashionTaskSnapshot(String user,String journey,String request,int revision,
        Map<String,Object> query,List<ColorConstraint> colors,GarmentTaskContract garmentTask,Set<String> overrides,String paletteVersion,
        com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Constraints requirements) {
    public FashionTaskSnapshot {
        if(user==null||user.isBlank()||journey==null||journey.isBlank()||request==null||request.isBlank()||revision<1)
            throw new IllegalArgumentException("Missing task snapshot identity");
        query=immutableMap(query==null?Map.of():query);colors=List.copyOf(colors);overrides=Set.copyOf(overrides);
        if(requirements==null)requirements=garmentTask==null?new com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Constraints(Objects.toString(query.get("category"),""),Set.of(),Set.of(),colors,List.of()):garmentTask.conditions();
        if(garmentTask!=null&&(!user.equals(garmentTask.user())||!journey.equals(garmentTask.journey())||!request.equals(garmentTask.sourceRequest())))
            throw new IllegalArgumentException("Task snapshot source mismatch");
    }
    private static Map<String,Object> immutableMap(Map<String,Object> source){
        var result=new LinkedHashMap<String,Object>();source.forEach((k,v)->result.put(k,immutable(v)));return Collections.unmodifiableMap(result);
    }
    private static Object immutable(Object v){
        if(v instanceof Map<?,?> m){var result=new LinkedHashMap<String,Object>();m.forEach((k,x)->result.put(k.toString(),immutable(x)));return Collections.unmodifiableMap(result);}
        if(v instanceof Collection<?> c)return c.stream().map(FashionTaskSnapshot::immutable).toList();return v;
    }
    public EffectiveColorPolicy policy(){return new EffectiveColorPolicy(colors);}
    public String fingerprint(){try{return PipelineDiagnostics.hash(new ObjectMapper().configure(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS,true)
        .writeValueAsString(List.of(query,colors,garmentTask==null?List.of():garmentTask.preserved(),
            List.of(requirements.category(),new TreeSet<>(requirements.hard()),new TreeSet<>(requirements.soft()),requirements.colors(),requirements.garments(),requirements.preserved()),new TreeSet<>(overrides),paletteVersion)));}
        catch(Exception invalid){throw new IllegalStateException("Cannot fingerprint task snapshot",invalid);}}
}
