package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.*;
import java.util.*;

/** Bounded, deduplicated coverage of already-qualified color alternatives. Never relaxes a filter. */
public final class FashionColorAlternativeSelection {
    private FashionColorAlternativeSelection() { }

    public static List<FashionExternalCandidate> merge(List<List<FashionExternalCandidate>> branches,int limit) {
        if(limit<=0)return List.of();
        if(limit==1)return branches.stream().flatMap(Collection::stream).sorted(Comparator
            .comparingInt((FashionExternalCandidate c)->c.colorMatch().priority())
            .thenComparing(Comparator.comparingDouble(FashionExternalCandidate::relevanceScore).reversed())).limit(1).toList();
        var priorities=new TreeSet<Integer>();
        branches.forEach(b->b.forEach(c->priorities.add(c.colorMatch().priority())));
        var chosen=new LinkedHashMap<String,FashionExternalCandidate>();
        // Exact main colors still precede alternatives and secondary-color decorations.
        for(int priority:priorities){
            var cursors=branches.stream().map(b->b.stream().filter(c->c.colorMatch().priority()==priority).iterator()).toList();
            boolean progressed;
            do{
                progressed=false;
                for(var cursor:cursors){
                    while(cursor.hasNext()){
                        var c=cursor.next();if(chosen.containsKey(c.candidateCode()))continue;
                        chosen.put(c.candidateCode(),c);progressed=true;break;
                    }
                    if(chosen.size()>=limit)return List.copyOf(chosen.values());
                }
            }while(progressed);
        }
        return List.copyOf(chosen.values());
    }

    /** Retain expert order within each branch, then enforce coverage on the final displayed page. */
    public static List<FashionExternalCandidate> balance(List<FashionExternalCandidate> ranked,
            EffectiveColorPolicy policy,String category,int limit) {
        var views=policy.searchBranches(category);
        if(views.size()<2)return ranked.stream().limit(Math.max(0,limit)).toList();
        var branches=new ArrayList<List<FashionExternalCandidate>>();var assigned=new HashSet<String>();
        for(var view:views){
            var options=view.constraints().stream().filter(c->!c.anyOfGroup().isBlank()
                &&EffectiveColorPolicy.overlaps(c.category(),category)).toList();
            var branch=ranked.stream().filter(c->options.stream().allMatch(option->matches(option,c))).toList();
            branches.add(branch);branch.forEach(c->assigned.add(c.candidateCode()));
        }
        var remaining=ranked.stream().filter(c->!assigned.contains(c.candidateCode())).toList();
        if(!remaining.isEmpty())branches.add(remaining);
        return merge(branches,limit);
    }

    private static boolean matches(ColorConstraint option,FashionExternalCandidate c){
        if(!option.applies(c.categoryCode(),c.subCategoryCode()))return false;
        // A white shirt with red print remains SECONDARY; its tier cannot displace an exact blue shirt.
        if(!"SECONDARY".equals(c.colorMatch().mode())&&option.matches(c.colorPrimary()))return true;
        return c.colorMatch().approximate()&&option.targets().contains(c.colorMatch().targetColor());
    }
}
