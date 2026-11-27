package com.example.ykdsummer.fashion.domain;

import java.util.*;

/** Structured visible conditions chosen by the LLM or UI; never an intent parser. */
public record FashionCompanionFilters(String color,String fit,String style,String pattern,String appearance,
        Map<String,List<String>> excluded,Map<String,String> shape) {
    public FashionCompanionFilters {
        color=FashionAttributeCatalog.normalize("COLOR","",color);fit=FashionAttributeCatalog.normalize("FIT","",fit);
        style=FashionAttributeCatalog.normalize("STYLE","",style);pattern=FashionAttributeCatalog.normalize("PATTERN","",pattern);
        appearance=FashionAttributeCatalog.normalize("FABRIC_APPEARANCE","",appearance);
        if(!appearance.isBlank()&&!FashionVisualFeatures.APPEARANCE.contains(appearance))throw new IllegalArgumentException("未知面料观感");
        var safe=new LinkedHashMap<String,List<String>>();
        if(excluded!=null)for(var e:excluded.entrySet()) {
            if(!FashionVisualFeatures.DIMENSIONS.contains(e.getKey())||"FIT_DIRECTION".equals(e.getKey()))throw new IllegalArgumentException("未知视觉排除条件");
            var values=e.getValue().stream().map(v->FashionAttributeCatalog.normalize(e.getKey(),"",v)).filter(v->!v.isBlank()).distinct().limit(6).toList();
            if(!values.isEmpty())safe.put(e.getKey(),values);
        }
        excluded=Map.copyOf(safe);shape=FashionAttributeCatalog.shape("",shape);
        if(!FashionVisualFeatures.SHAPE_DIMENSIONS.containsAll(shape.keySet()))throw new IllegalArgumentException("未知版型条件");
    }
    public static FashionCompanionFilters empty(){return new FashionCompanionFilters("","","","","",Map.of(),Map.of());}
    public boolean accepts(FashionExternalCandidate c) {
        if((!excluded.getOrDefault("COLOR",List.of()).isEmpty()||!excluded.getOrDefault("COLOR_TONE",List.of()).isEmpty())
                &&Set.of("","UNKNOWN","UNSPECIFIED","NONE","NOT_APPLICABLE").contains(c.colorPrimary()))return false;
        return FashionColorPolicy.accepts(color,c)&&(fit.isBlank()||FashionAttributeCatalog.matches("FIT",c.categoryCode(),fit,c.fitCode()))
            &&(style.isBlank()||c.styleTags().stream().anyMatch(s->FashionAttributeCatalog.matches("STYLE",c.categoryCode(),style,s)))&&(pattern.isBlank()||FashionAttributeCatalog.matches("PATTERN",c.categoryCode(),pattern,c.patternCode()))
            &&(appearance.isBlank()||c.fabricAppearanceTags().contains(appearance))
            &&shape.entrySet().stream().allMatch(e->FashionAttributeCatalog.matches(e.getKey(),FashionAttributeCatalog.garmentCategory(c.categoryCode(),c.subCategoryCode()),e.getValue(),c.visibleShapeFacts().get(e.getKey())))
            &&excluded.entrySet().stream().noneMatch(e->e.getValue().stream().anyMatch(v->switch(e.getKey()) {
                case "COLOR"->FashionVisualFeatures.excludedColorMatches(v,c.colorPrimary())
                    ||c.secondaryColors().stream().anyMatch(color->FashionVisualFeatures.excludedColorMatches(v,color));
                case "COLOR_TONE"->v.equals(FashionVisualFeatures.colorTone(c.colorPrimary()));
                case "FIT"->FashionAttributeCatalog.matches("FIT",c.categoryCode(),v,c.fitCode());case "STYLE"->c.styleTags().stream().anyMatch(s->FashionAttributeCatalog.matches("STYLE",c.categoryCode(),v,s));case "PATTERN"->FashionAttributeCatalog.matches("PATTERN",c.categoryCode(),v,c.patternCode());
                case "FABRIC_APPEARANCE"->c.fabricAppearanceTags().contains(v);
                case "LENGTH","SLEEVE","LEG_SHAPE","SILHOUETTE"->FashionAttributeCatalog.matches(e.getKey(),FashionAttributeCatalog.garmentCategory(c.categoryCode(),c.subCategoryCode()),v,c.visibleShapeFacts().get(e.getKey()));default->false;}));
    }
}
