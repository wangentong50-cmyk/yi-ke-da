package com.example.ykdsummer.storefront;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import java.util.*;

/** Request-seeded exploration of an already validated pool. Does not infer intent or relax filters. */
final class StorefrontRecommendationExplorer {
    private StorefrontRecommendationExplorer() { }
    static List<FashionExternalCandidate> select(List<FashionExternalCandidate> pool,Set<String> recent,String seed,int limit) {
        return select(pool,recent,seed,limit,Map.of());
    }
    static List<FashionExternalCandidate> select(List<FashionExternalCandidate> pool,Set<String> recent,String seed,int limit,Map<String,Double> scores) {
        var priorities=pool.stream().map(c->c.colorMatch().priority()).distinct().sorted().toList();
        if(priorities.size()>1) {
            var result=new ArrayList<FashionExternalCandidate>();
            for(int priority:priorities){if(result.size()>=limit)break;
                result.addAll(select(pool.stream().filter(c->c.colorMatch().priority()==priority).toList(),recent,seed,limit-result.size(),scores));}
            return List.copyOf(result);
        }
        if(!priorities.isEmpty()&&priorities.getFirst()>0)return pool.stream().sorted(com.example.ykdsummer.fashion.domain.FashionColorMatch.ordering()).limit(limit).toList();
        var ranked=new ArrayList<>(pool);
        ranked.sort(Comparator.comparingDouble((FashionExternalCandidate c)->scores.getOrDefault(c.candidateCode(),c.relevanceScore())).reversed());
        // Vector and structured lanes have different score ranges. A rank tier is shared by both;
        // an absolute score gap would discard valid structured alternatives and shrink six choices to two.
        int tier=Math.min(ranked.size(),Math.max(limit,(int)Math.ceil(ranked.size()*.75)));
        var remaining=new ArrayList<>(ranked.subList(0,tier));
        var random=new Random(Objects.hash(seed,"qualified-exploration-v2"));
        Map<String,Double> exploration=new HashMap<>();
        for(var c:pool)exploration.put(c.candidateCode(),random.nextDouble()*.06);
        var selected=new ArrayList<FashionExternalCandidate>();
        Map<String,Integer> categories=new HashMap<>(),colors=new HashMap<>();
        Set<String> images=new HashSet<>();
        while(!remaining.isEmpty()&&selected.size()<limit) {
            FashionExternalCandidate choice=null;double score=Double.NEGATIVE_INFINITY;
            for(var c:remaining) {
                boolean explore=selected.size()>=(limit+1)/2;
                double base=explore?.20-ranked.indexOf(c)*.005:scores.getOrDefault(c.candidateCode(),c.relevanceScore());
                double value=base+exploration.get(c.candidateCode())-(recent.contains(c.candidateCode())?(explore?.20:.12):0)
                    -categories.getOrDefault(c.subCategoryCode(),0)*.035-colors.getOrDefault(c.colorPrimary(),0)*.02
                    -(c.imageSha256()!=null&&!c.imageSha256().isBlank()&&images.contains(c.imageSha256())?.20:0);
                if(value>score){choice=c;score=value;}
            }
            remaining.remove(choice);selected.add(choice);
            categories.merge(choice.subCategoryCode(),1,Integer::sum);colors.merge(choice.colorPrimary(),1,Integer::sum);
            if(choice.imageSha256()!=null&&!choice.imageSha256().isBlank())images.add(choice.imageSha256());
        }
        return List.copyOf(selected);
    }
}
