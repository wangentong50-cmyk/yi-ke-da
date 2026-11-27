package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.weather.StoreWeatherPolicy;
import java.util.*;

/** Shared verified evidence gates. These codes are model output/data, never language routing. */
public final class FashionRecommendationPolicy {
    private FashionRecommendationPolicy(){}
    /** Weather is advice for shopping, not an implicit authorization gate. */
    public static boolean weatherAccepts(StoreWeatherPolicy.Snapshot w,boolean offSeason,boolean layering,FashionReferenceGarment g) {
        return true;
    }
    public static boolean weatherSuitable(StoreWeatherPolicy.Snapshot w,boolean offSeason,boolean layering,List<String> seasons) {
        if(w==null||offSeason||layering)return true;
        if(seasons.isEmpty()||seasons.contains("ALL_SEASON"))return true;
        if(w.temperature()>=28)return seasons.contains("SUMMER");
        if(w.temperature()<=10)return seasons.contains("WINTER");
        return seasons.contains("SPRING")||seasons.contains("AUTUMN")||seasons.contains("SUMMER")&&w.temperature()>=23;
    }
    public record WeatherGarment(String category,List<String> seasons){}
    public static String weatherAdvice(StoreWeatherPolicy.Snapshot w,boolean offSeason,boolean layering,List<WeatherGarment> garments){
        if(offSeason)return "";
        if(w==null)return "";
        var mismatched=garments.stream().filter(g->!weatherSuitable(w,false,layering,g.seasons())).toList();
        String current="当前"+w.temperature()+"℃，";
        if(mismatched.isEmpty())return "";
        String prefix=mismatched.size()==garments.size()?"夏季款":"部分为夏季款";
        if(w.temperature()<23&&mismatched.stream().allMatch(g->g.seasons().contains("SUMMER")&&!g.seasons().contains("WINTER")))
            return current+prefix+(mismatched.stream().allMatch(g->"TOP".equals(g.category()))?"可搭外套穿。":"请注意保暖。");
        if(w.temperature()>10&&mismatched.stream().allMatch(g->g.seasons().contains("WINTER")))return current+"冬季款可能偏热。";
        return current+"部分款式需留意季节适配。";
    }
    public static boolean colorEvidenceAccepts(FashionReferenceGarment g,boolean explicitNegativeColor,List<FashionUserPreference> prefs,Set<String> overrides) {
        if(!FashionColorPolicy.evidenceUsable(g.attributesJson()))return false;
        // Durable color preferences only constrain the primary. Secondary-color completeness
        // is still mandatory for an explicit current request excluding significant colors.
        if(explicitNegativeColor&&!FashionColorPolicy.negativeEvidenceUsable(g.attributesJson()))return false;
        for(var p:prefs)if("COLOR".equals(p.dimensionCode())&&"NEGATIVE".equals(p.polarity())&&!FashionRecommendationPreferences.isSoftNegative(p)
                &&FashionPreferenceScope.applies(p.scopeType(),p.scopeCode(),g.categoryCode(),g.subCategoryCode())&&!overrides.contains(VisualRecommendationContext.key(p))
                &&!FashionColorTaxonomy.code(p.valueCode()).equals(FashionColorTaxonomy.family(p.valueCode()))
                &&!FashionColorPolicy.fineEvidenceUsable(p.valueCode(),g.colorPrimary(),g.attributesJson()))return false;
        String color=g.colorPrimary();
        if(color!=null&&!color.isBlank()&&FashionColorTaxonomy.recognized(color))return true;
        if(explicitNegativeColor)return false;
        return prefs.stream().noneMatch(p->"NEGATIVE".equals(p.polarity())&&!FashionRecommendationPreferences.isSoftNegative(p)
            &&Set.of("COLOR","COLOR_TONE").contains(p.dimensionCode())
            &&FashionPreferenceScope.applies(p.scopeType(),p.scopeCode(),g.categoryCode(),g.subCategoryCode())
            &&!overrides.contains(VisualRecommendationContext.key(p)));
    }
}
