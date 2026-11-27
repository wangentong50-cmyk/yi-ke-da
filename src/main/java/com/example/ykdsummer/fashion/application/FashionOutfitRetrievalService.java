package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Service;

/** Bounded joint retrieval over independently qualified slots; never fills an outfit with a wrong category. */
@Service
@ConditionalOnBean(FashionDatasetCandidateService.class)
public class FashionOutfitRetrievalService {
    private final FashionDatasetCandidateService catalog;
    private final FashionReferenceService references;
    private final FashionRecommendationPreferences preferences;
    @Autowired(required=false) private FashionDecisionEvidenceStore journal;
    @Autowired(required=false) private com.example.ykdsummer.weather.StoreWeatherPolicy weatherPolicy;
    public FashionOutfitRetrievalService(FashionDatasetCandidateService catalog,FashionReferenceService references,FashionRecommendationPreferences preferences){
        this.catalog=catalog;this.references=references;this.preferences=preferences;
    }
    public List<FashionSelectedOutfitStore.Option> retrieve(String user,List<FashionGarmentRequirement> requirements,String semanticQuery,int limit,Set<String> exclusions){
        FashionGarmentRequirement.validateSlots(requirements);
        var prefs=preferences.forUser(user);var rejected=preferences.excludedForUser(user);
        var initialFacts=VisualRecommendationContext.facts();
        var observation=initialFacts.weather();
        if(observation==null&&!initialFacts.withoutWeather()&&weatherPolicy!=null)try{observation=weatherPolicy.current();}catch(RuntimeException unavailable){/* Advice is optional; retrieval continues. */}
        final var weather=observation;
        var pools=new ArrayList<List<FashionExternalCandidate>>();
        for(var slot:requirements){
            checkBudget();
            String color=EffectiveColorContext.effective().searchColor(slot.category());
            var previous=VisualRecommendationContext.snapshot();
            var facts=previous==null?VisualRecommendationContext.Facts.empty():previous.facts();
            boolean offSeason=Boolean.TRUE.equals(facts.query().get("offSeason"));
            boolean layering=Boolean.TRUE.equals(facts.query().get("layering"));
            java.util.function.Predicate<FashionReferenceGarment> gate=slot::accepts;
            FashionDatasetSearchResult result;
            try(var context=VisualRecommendationContext.open(new VisualRecommendationContext.State(previous==null?Set.of():previous.overridden(),
                    gate,previous==null?"":previous.occasion(),facts,gate));
                var experts=com.example.ykdsummer.ai.orchestration.AgentExpertContext.suspend()){
                // The shared service enforces category, current color policy, negative preferences, image versions and exclusions.
                result=catalog.searchForStyling(new FashionProductSearch("",slot.category(),color,"","","","",null,null,16),
                    semanticQuery+"；当前检索部位="+slot.role()+"，品类="+slot.category(),prefs,rejected);
            }
            var qualified=result.candidates().stream().filter(c->!rejected.contains(c.candidateCode()))
                .filter(c->current(c,slot,prefs).isPresent()).limit(16).toList();
            pools.add(qualified);
            if(journal!=null)journal.record("OUTFIT_SLOT_RETRIEVAL",Map.of("slot",slot,"queryColor",color,"qualified",qualified,
                "structuredScans",result.structuredScans(),"scanLimited",result.structuredBudgetLimited()),0,qualified.size());
            if(qualified.isEmpty()&&result.structuredBudgetLimited())throw new IncompleteSearchException();
            if(qualified.isEmpty()){com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.outcome("NO_MATCHING_OUTFIT_SLOT");return List.of();}
        }
        var combinations=new ArrayList<Combination>();
        combine(pools,0,new ArrayList<>(),0,combinations);
        combinations.sort(Comparator.comparingInt(Combination::rankCost));
        if(combinations.size()>512)combinations.subList(512,combinations.size()).clear();
        var result=new ArrayList<FashionSelectedOutfitStore.Option>();
        var seen=new HashSet<String>();var uses=new HashMap<String,Integer>();var rejectedCombinations=new HashMap<String,Integer>();int attempted=0;
        while(result.size()<limit&&!combinations.isEmpty()){
            checkBudget();
            var next=combinations.stream().min(Comparator.comparingInt(Combination::worstColorTier)
                .thenComparingInt(Combination::colorTierSum).thenComparingDouble(c->c.score(uses))).orElseThrow();
            combinations.remove(next);attempted++;
            var garments=new ArrayList<FashionReferenceGarment>();boolean valid=true;
            for(int i=0;i<requirements.size();i++){
                var g=current(next.items().get(i),requirements.get(i),prefs);if(g.isEmpty()){valid=false;break;}garments.add(g.get());
            }
            if(!valid||!EffectiveColorContext.effective().acceptsOutfit(garments)){rejectedCombinations.merge(!valid?"STALE_ASSET_OR_SLOT_GATE":"COLOR_CONTRACT",1,Integer::sum);continue;}
            var refs=next.items().stream().map(FashionOutfitRetrievalService::reference).toList();
            String summary=next.items().stream().map(FashionOutfitRetrievalService::summary).collect(java.util.stream.Collectors.joining(" + "));
            String advice=FashionRecommendationPolicy.weatherAdvice(weather,Boolean.TRUE.equals(initialFacts.query().get("offSeason")),Boolean.TRUE.equals(initialFacts.query().get("layering")),
                garments.stream().map(g->new FashionRecommendationPolicy.WeatherGarment(g.categoryCode(),g.seasonTags())).toList());
            var evidence=new ArrayList<>(List.of("各部位品类与属性分别校验","允许跨Look组合真实单品","颜色替代按现行策略并标明实际颜色"));
            if(!advice.isBlank())evidence.add("天气提醒："+advice);
            var option=new FashionSelectedOutfitStore.Option(result.size()+1,refs,summary,"QUALIFIED_SLOT_RETRIEVAL",evidence,requirements);
            String key=FashionSelectedOutfitStore.identityKey(option);
            if(exclusions.contains(key)||!seen.add(key)){rejectedCombinations.merge("ALREADY_SHOWN_OR_DUPLICATE",1,Integer::sum);continue;}
            result.add(option);next.items().forEach(c->uses.merge(c.candidateCode(),1,Integer::sum));
        }
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("OUTFIT_COMBINATION_DIAGNOSTICS",Map.of("attempted",attempted,"rejectedReasons",rejectedCombinations,"poolSizes",pools.stream().map(List::size).toList(),"requested",limit,"returned",result.size()));
        if(journal!=null)journal.record("OUTFIT_COMBINATION",Map.of("requirements",requirements,"boundedCombinations",Math.min(512,pools.stream().mapToInt(List::size).reduce(1,(a,b)->a*b)),
            "selected",result,"returned",result.size(),"requested",limit),0,result.size());
        if(journal!=null)journal.record("WEATHER_ADVISORY",Map.of("mode","DISPLAY_WITH_ADVICE","advice",result.stream().flatMap(o->o.evidence().stream()).filter(s->s.startsWith("天气提醒：")).distinct().toList()),0,result.size());
        return List.copyOf(result);
    }
    public Optional<FashionReferenceGarment> current(FashionExternalCandidate c,FashionGarmentRequirement slot,List<FashionUserPreference> prefs){
        checkBudget();
        return references.activeById(c.sourceLookId()).stream().flatMap(l->l.garments().stream()).filter(g->g.itemIndex()==c.sourceItemIndex()
            &&Objects.equals(g.cutoutAssetId(),c.imageAssetId())&&g.cutoutAssetVersion()==c.imageAssetVersion()
            &&Objects.equals(g.cutoutSha256(),c.imageSha256())&&slot.accepts(g)&&EffectiveColorContext.accepts(g)
            &&FashionRecommendationPolicy.colorEvidenceAccepts(g,false,prefs,Set.of())
            &&prefs.stream().noneMatch(p->"NEGATIVE".equals(p.polarity())&&!FashionRecommendationPreferences.isSoftNegative(p)&&FashionVisualFeatures.matches(g,p)))
            .filter(g->catalog.image(c).isPresent()).findFirst();
    }
    private static FashionSelectedOutfitStore.Garment reference(FashionExternalCandidate c){return new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,c.candidateCode(),c.displayName(),c.categoryCode(),c.subCategoryCode(),c.colorPrimary(),FashionReferenceImportService.PUBLIC_ASSET_OWNER,c.imageAssetId(),c.imageAssetVersion());}
    private static String summary(FashionExternalCandidate c){return c.displayName()+(c.approximateColor()?"（替代色："+FashionColorTaxonomy.label(c.colorPrimary())+"）":"");}
    private static void checkBudget(){var budget=com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder.current().orElse(null);if(budget!=null&&budget.remainingTimeMillis()<=0)throw new IllegalStateException("本次检索达到处理时限，请按原条件重试");EffectiveColorContext.verifyCurrent();}
    private static void combine(List<List<FashionExternalCandidate>> pools,int index,List<FashionExternalCandidate> selected,int rankCost,List<Combination> out){
        if(out.size()>=4096)return;
        if(index==pools.size()){out.add(new Combination(List.copyOf(selected),rankCost));return;}
        var pool=pools.get(index);
        for(int i=0;i<pool.size()&&out.size()<4096;i++){
            var c=pool.get(i);if(selected.stream().anyMatch(old->old.candidateCode().equals(c.candidateCode())||!old.imageSha256().isBlank()&&old.imageSha256().equals(c.imageSha256())))continue;
            selected.add(c);combine(pools,index+1,selected,rankCost+i,out);selected.removeLast();
        }
    }
    private record Combination(List<FashionExternalCandidate> items,int rankCost){
        int worstColorTier(){return items.stream().mapToInt(c->c.colorMatch().priority()).max().orElse(0);}
        int colorTierSum(){return items.stream().mapToInt(c->c.colorMatch().priority()).sum();}
        double score(Map<String,Integer> used){return rankCost+items.stream().mapToDouble(c->4*used.getOrDefault(c.candidateCode(),0)
            +(c.colorMatch().deltaE2000()==null?0:c.colorMatch().deltaE2000()/100)).sum();}
    }
    public static class IncompleteSearchException extends RuntimeException {
        public IncompleteSearchException(){super("这次只检查了部分目录，还不能确定有没有符合各部位要求的搭配。条件已保留，可以按原条件重试。");}
    }
}
