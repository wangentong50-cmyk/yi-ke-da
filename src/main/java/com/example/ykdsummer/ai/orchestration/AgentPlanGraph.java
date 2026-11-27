package com.example.ykdsummer.ai.orchestration;

import java.util.*;

/** Validated dependencies. Only registered backend actions may be scheduled. */
public final class AgentPlanGraph {
    private AgentPlanGraph(){}
    public record Step(String id,String action,List<String> dependsOn,String inputFingerprint) {
        public Step {dependsOn=List.copyOf(dependsOn);}
    }
    public static List<Step> validate(List<Step> steps,Set<String> allowedActions) {
        if(steps==null||steps.isEmpty()||steps.size()>20)throw new IllegalArgumentException("Invalid plan size");
        Map<String,Step> indexed=new LinkedHashMap<>();
        for(var s:steps) {
            if(s.id()==null||!s.id().matches("[A-Za-z0-9_-]{1,64}")||!allowedActions.contains(s.action())
                    ||indexed.putIfAbsent(s.id(),s)!=null)throw new IllegalArgumentException("Invalid plan action or step");
        }
        Set<String> done=new HashSet<>();
        while(done.size()<steps.size()) {
            int before=done.size();
            for(var s:steps) if(!done.contains(s.id())&&done.containsAll(s.dependsOn()))done.add(s.id());
            if(before==done.size())throw new IllegalArgumentException("Cyclic or missing plan dependency");
        }
        return List.copyOf(steps);
    }
    public static List<Step> ready(List<Step> steps,Set<String> completed) {
        return steps.stream().filter(s->!completed.contains(s.id())&&completed.containsAll(s.dependsOn())).toList();
    }
    public static Set<String> reusable(List<Step> old,List<Step> revised,Set<String> completed) {
        Map<String,Step> prior=new HashMap<>();old.forEach(s->prior.put(s.id(),s));
        Set<String> reused=new HashSet<>();
        boolean changed;
        do {
            changed=false;
            for(var s:revised) {
                var previous=prior.get(s.id());
                if(!reused.contains(s.id())&&completed.contains(s.id())&&previous!=null
                        &&s.action().equals(previous.action())&&s.inputFingerprint().equals(previous.inputFingerprint())
                        &&s.dependsOn().equals(previous.dependsOn())&&reused.containsAll(s.dependsOn()))
                    changed|=reused.add(s.id());
            }
        } while(changed);
        return Set.copyOf(reused);
    }
}
