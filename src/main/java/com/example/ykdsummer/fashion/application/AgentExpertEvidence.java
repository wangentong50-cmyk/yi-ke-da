package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.orchestration.AgentExpertContract.*;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import java.util.*;

/** Only actual, already filtered catalog records cross the expert boundary. */
public final class AgentExpertEvidence {
    private AgentExpertEvidence() { }
    public static Candidate temporaryFact(com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore.Reference r) {
        var facts=new LinkedHashMap<String,Object>();
        facts.put("color",r.color()); facts.put("pattern",r.pattern()); facts.put("description",r.description());
        facts.put("fit",r.confidence()!=null&&r.confidence().compareTo(new java.math.BigDecimal("0.85"))>=0
                &&r.fitConfidence().compareTo(new java.math.BigDecimal("0.85"))>=0?r.fit():"UNKNOWN");
        facts.put("fitConfidence",r.fitConfidence());
        if(r.confidence()!=null)facts.put("confidence",r.confidence());
        return new Candidate(r.id(),r.assetId(),r.version(),r.contentHash(),r.category(),facts);
    }
    public static Candidate fact(FashionExternalCandidate c) {
        var facts=new LinkedHashMap<String,Object>(Map.of("subCategory",c.subCategoryCode(),"color",c.colorPrimary(),
                "fit",c.fitCode(),"pattern",c.patternCode(),"style",c.styleTags(),
                "appearance",c.fabricAppearanceTags(),"shape",c.visibleShapeFacts(),"occasion",c.occasionTags(),"colorEvidence",c.visualColorEvidence()));
        var match=c.colorMatch()==null?com.example.ykdsummer.fashion.domain.FashionColorMatch.unspecified():c.colorMatch();
        facts.put("colorMatch",Map.of("mode",match.mode(),"targetColor",match.targetColor(),"actualColor",match.actualColor(),
            "basis",match.basis(),"difference",match.difference(),"policyVersion",match.policyVersion()));
        return new Candidate(c.candidateCode(),c.imageAssetId(),c.imageAssetVersion(),c.imageSha256(),c.categoryCode(),facts);
    }
    public static boolean verifiable(List<FashionExternalCandidate> pool) {
        return pool.size()<=60 && pool.stream().allMatch(c -> c != null && !c.candidateCode().isBlank()
                && !c.imageAssetId().isBlank() && c.imageAssetVersion()>0)
                && pool.stream().map(FashionExternalCandidate::candidateCode).distinct().count()==pool.size();
    }
    public static List<FashionExternalCandidate> reorder(List<FashionExternalCandidate> pool, List<String> ids) {
        var indexed=new LinkedHashMap<String,FashionExternalCandidate>(); pool.forEach(c->indexed.put(c.candidateCode(),c));
        if(ids.size()!=indexed.size() || !indexed.keySet().equals(new HashSet<>(ids))) return pool;
        return ids.stream().map(indexed::get).toList();
    }
}
