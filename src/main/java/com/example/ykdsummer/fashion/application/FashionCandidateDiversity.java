package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** Advisory diversity over an already accepted pool; exact qualification and explicit preferences win. */
public final class FashionCandidateDiversity {
    private FashionCandidateDiversity(){}
    public static List<FashionExternalCandidate> choose(List<FashionExternalCandidate> ranked,JsonNode constraints,String anchorPattern,int count){
        int limit=Math.max(0,count);var remaining=new ArrayList<>(ranked.stream().sorted(com.example.ykdsummer.fashion.domain.FashionColorMatch.ordering()).toList());
        if(constraints.path("query").path("preferred").size()>0||constraints.path("preferences").size()>0)return remaining.stream().limit(limit).toList();
        boolean color=constraints.path("query").path("color").asText("").isBlank()&&constraints.path("query").path("palette").asText("").isBlank();
        boolean pattern=constraints.path("query").path("pattern").asText("").isBlank();
        var colors=new HashMap<String,Integer>();var patterns=new HashMap<String,Integer>();var selected=new ArrayList<FashionExternalCandidate>();
        var rank=new HashMap<String,Integer>();for(int i=0;i<remaining.size();i++)rank.put(remaining.get(i).candidateCode(),i);
        while(selected.size()<limit&&!remaining.isEmpty()){
            int priority=remaining.stream().mapToInt(c->c.colorMatch().priority()).min().orElse(0);
            if(priority>0){var next=remaining.stream().min(com.example.ykdsummer.fashion.domain.FashionColorMatch.ordering()).orElseThrow();remaining.remove(next);selected.add(next);continue;}
            var next=remaining.stream().filter(c->c.colorMatch().priority()==priority).max(Comparator.comparingDouble(c->{
                double score=1-rank.get(c.candidateCode())/(double)Math.max(1,ranked.size());
                if(color)score-=.28*Math.max(0,colors.getOrDefault(c.colorPrimary(),0)-1);
                if(pattern)score-=.28*Math.max(0,patterns.getOrDefault(c.patternCode(),0)-1);
                if(pattern&&Set.of("STRIPED","CHECKED","PRINTED","PLAID").contains(anchorPattern)&&selected.isEmpty()&&"SOLID".equals(c.patternCode()))score+=.10;
                return score;
            })).orElseThrow();remaining.remove(next);selected.add(next);colors.merge(next.colorPrimary(),1,Integer::sum);patterns.merge(next.patternCode(),1,Integer::sum);
        }
        return List.copyOf(selected);
    }
}
