package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.ai.orchestration.AgentToolCatalog.CapabilityPackage;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;

/** A confirmed button executes the server-held search sheet, rather than asking a model to refill it. */
public final class ConfirmedPhotoSearchPlan {
    private static final ObjectMapper JSON=new ObjectMapper();
    private ConfirmedPhotoSearchPlan() { }
    public static SearchEvidenceContext.Source capture(String user,String sourceRequest,String serializedQuery,
            LlmToolRoutePlanner.Reference reference,String target) {
        return capture(user,sourceRequest,serializedQuery,reference,target,"SEARCH_EXTERNAL_CANDIDATES");
    }
    public static SearchEvidenceContext.Source capture(String user,String sourceRequest,String serializedQuery,
            LlmToolRoutePlanner.Reference reference,String target,String action) {
        if(!Set.of("SEARCH_EXTERNAL_CANDIDATES","MORE_OPTIONS").contains(action))throw new IllegalArgumentException("已确认照片检索动作无效");
        var owner=RecommendationPreferenceContext.current();
        if(owner==null||!owner.userId().equals(user)||owner.journeyId().isBlank())throw new IllegalArgumentException("已确认检索单缺少当前会话归属");
        StorefrontVisualGuideService.Query q;
        try{q=JSON.readValue(serializedQuery,StorefrontVisualGuideService.Query.class);}catch(Exception invalid){throw new IllegalArgumentException("已确认检索单不可读",invalid);}
        String category=q.category().isBlank()?target:q.category();
        if(!FashionAttributeCatalog.sameCategoryFamily(category,target)&&!(target.equals("TOP")&&FashionAttributeCatalog.sameCategoryFamily(category,"OUTERWEAR")))
            throw new IllegalArgumentException("已确认检索单与照片搭配目标不一致");
        String role=FashionAttributeCatalog.sameCategoryFamily(category,"BOTTOM")?"BOTTOM":FashionAttributeCatalog.sameCategoryFamily(category,"OUTERWEAR")?"OUTERWEAR":"TOP";
        String prefix="已核验检索单["+sourceRequest+"] ";
        var predicates=new ArrayList<FashionQueryPredicate>();
        var evidence=new ArrayList<String>();evidence.add(q.intent());
        add(predicates,evidence,prefix,"FIT",q.fit(),FashionQueryPredicate.Polarity.INCLUDE,FashionQueryPredicate.Strength.HARD);
        add(predicates,evidence,prefix,"STYLE",q.style(),FashionQueryPredicate.Polarity.INCLUDE,FashionQueryPredicate.Strength.HARD);
        add(predicates,evidence,prefix,"PATTERN",q.pattern(),FashionQueryPredicate.Polarity.INCLUDE,FashionQueryPredicate.Strength.HARD);
        q.shape().forEach((key,value)->add(predicates,evidence,prefix,key,value,FashionQueryPredicate.Polarity.INCLUDE,FashionQueryPredicate.Strength.HARD));
        q.preferred().forEach((key,value)->add(predicates,evidence,prefix,key,value,FashionQueryPredicate.Polarity.INCLUDE,FashionQueryPredicate.Strength.SOFT));
        q.excluded().forEach((key,values)->{if(!Set.of("COLOR","COLOR_TONE").contains(key))values.forEach(value->add(predicates,evidence,prefix,key,value,FashionQueryPredicate.Polarity.EXCLUDE,FashionQueryPredicate.Strength.HARD));});
        for(var p:q.predicates())if(!predicates.contains(p)){predicates.add(p);evidence.add(p.evidence());}
        String categoryEvidence=prefix+"query.category";evidence.add(categoryEvidence);
        var colors=EffectiveColorContext.current().constraints().stream().filter(c->PlannedColorPolicy.covers(c,category)).toList();
        if(!q.color().isBlank()&&colors.stream().noneMatch(c->c.operation()==ColorConstraint.Operation.INCLUDE&&PlannedColorPolicy.matchesQuery(c,q.color())))
            throw new IllegalArgumentException("已确认颜色缺少对应的有效合同");
        for(String color:q.excluded().getOrDefault("COLOR",List.of()))if(colors.stream().noneMatch(c->c.operation()==ColorConstraint.Operation.EXCLUDE&&c.strength()==ColorConstraint.Strength.HARD&&PlannedColorPolicy.matchesQuery(c,color)))
            throw new IllegalArgumentException("已确认颜色排除缺少对应的有效合同");
        evidence.addAll(colors.stream().map(ColorConstraint::evidence).toList());
        String tool=q.outfitCount()>0?"search_quoted_companions":"search_temporary_garment_candidates";
        var kept=q.outfitCount()>0?List.of(new FashionPreservedGarment("BOTTOM".equals(target)?"TOP":"BOTTOM","OWN_PHOTO",reference.id(),"")):List.<FashionPreservedGarment>of();
        var plan=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of(tool),"",q.outfitCount()>0?"SEARCH_QUOTED_COMPANIONS":"SEARCH_TEMPORARY_GARMENT",action,
            Set.of(CapabilityPackage.TEMPORARY_GARMENT_SEARCH),List.of(reference),q.outfitCount()>0?"EXTERNAL_CANDIDATE":"TEMPORARY_IMAGE",target,
            new LlmToolRoutePlanner.Constraints(category,Set.of(),q.intent().isBlank()?Set.of():Set.of(q.intent()),colors,
                List.of(new FashionGarmentRequirement(role,category,categoryEvidence,predicates)),kept),
            List.of(new LlmToolRoutePlanner.Step("search","SEARCH",tool,List.of())),false,1);
        return new SearchEvidenceContext.Source(user,owner.journeyId(),sourceRequest,String.join("\n",evidence),plan,System.currentTimeMillis(),true);
    }
    private static void add(List<FashionQueryPredicate> predicates,List<String> evidence,String prefix,String key,String value,FashionQueryPredicate.Polarity polarity,FashionQueryPredicate.Strength strength){
        if(value==null||value.isBlank()||Set.of("COLOR","COLOR_TONE").contains(key))return;
        FashionQueryPredicate.Attribute attribute;
        try{attribute=FashionQueryPredicate.Attribute.valueOf(key);}catch(IllegalArgumentException notAPredicate){return;} // The original Query still executes appearance, palette and category alternatives.
        String proof=prefix+key+"/"+polarity+"/"+strength;evidence.add(proof);
        predicates.add(new FashionQueryPredicate(attribute,polarity,value,strength,proof));
    }
}
