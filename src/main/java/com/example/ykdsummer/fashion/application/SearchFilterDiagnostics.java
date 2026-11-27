package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.orchestration.PipelineDiagnostics;
import com.example.ykdsummer.fashion.domain.FashionReferenceGarment;
import java.util.*;

/** Aggregates rejections, never emits one database row for every scanned garment. */
public final class SearchFilterDiagnostics implements AutoCloseable {
    private static final ThreadLocal<SearchFilterDiagnostics> CURRENT=new ThreadLocal<>();
    private final SearchFilterDiagnostics previous;
    private final Set<String> seen=new HashSet<>();
    private final Map<String,Integer> counts=new TreeMap<>();
    private final Map<String,List<Map<String,Object>>> examples=new TreeMap<>();
    private SearchFilterDiagnostics(){previous=CURRENT.get();CURRENT.set(this);}
    public static SearchFilterDiagnostics open(){return new SearchFilterDiagnostics();}
    public static int count(String reason){var state=CURRENT.get();return state==null?0:state.counts.getOrDefault(reason,0);}
    public static void colorRejected(EffectiveColorPolicy policy,FashionReferenceGarment garment){
        rejected("COLOR_POLICY_OR_UNKNOWN_EVIDENCE",garment);
        if(policy.missingEvidence(garment))rejected("COLOR_EVIDENCE_INCOMPLETE",garment);
    }
    public static String emptyColorExplanation(){return count("COLOR_EVIDENCE_INCOMPLETE")>0
        ?"部分商品的颜色尚未核实，暂时无法确认有符合要求的款式。可以调整颜色要求再看看。":"";}
    public static void rejected(String reason,FashionReferenceGarment g){
        var state=CURRENT.get();if(state==null||g==null||state.seen.size()>=10000)return;
        String key=reason+":"+g.referenceLookId()+":"+g.itemIndex();if(!state.seen.add(key))return;
        state.counts.merge(reason,1,Integer::sum);
        var samples=state.examples.computeIfAbsent(reason,k->new ArrayList<>());
        if(samples.size()<3)samples.add(Map.of("lookId",g.referenceLookId(),"itemIndex",g.itemIndex(),"category",Objects.toString(g.subCategoryCode(),""),
            "length",Objects.toString(g.lengthCode(),""),"color",Objects.toString(g.colorPrimary(),"")));
    }
    @Override public void close(){
        try{if(!counts.isEmpty())PipelineDiagnostics.record("FILTER_REJECTIONS",Map.of("countScope","UNIQUE_GARMENT_AND_REASON_PER_REQUEST","reasons",counts,"examples",examples));}
        finally{if(previous==null)CURRENT.remove();else CURRENT.set(previous);}
    }
}
