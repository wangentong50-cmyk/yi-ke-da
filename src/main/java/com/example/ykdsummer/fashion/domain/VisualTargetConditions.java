package com.example.ykdsummer.fashion.domain;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;

/** Current target requirements from owned, persisted semantic state. No language or anchor-description parsing. */
public final class VisualTargetConditions {
    private static final ObjectMapper JSON=new ObjectMapper();
    private final com.fasterxml.jackson.databind.JsonNode query;
    public VisualTargetConditions(Map<String,Object> facts) { query=JSON.valueToTree(facts==null?Map.of():facts); }
    public String value(String key){return query.path(key).asText("");}
    public VisualTargetConditions withoutPositiveColor(){var next=(com.fasterxml.jackson.databind.node.ObjectNode)query.deepCopy();next.put("color","");return new VisualTargetConditions(JSON.convertValue(next,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}));}
    public VisualTargetConditions afterFeedback(List<FashionPreferenceUpdate> updates) {
        var next=(com.fasterxml.jackson.databind.node.ObjectNode)query.deepCopy();
        for(var p:updates)if("NEGATIVE".equals(p.polarity())) {
            String key=switch(p.dimensionCode()){case "COLOR"->"color";case "FIT"->"fit";case "STYLE"->"style";case "PATTERN"->"pattern";case "FABRIC_APPEARANCE"->"appearance";default->"";};
            if(!key.isBlank()&&p.valueCode().equals(value(key)))next.put(key,"");
            if("COLOR_TONE".equals(p.dimensionCode())&&p.valueCode().equals(value("palette")))next.put("palette","");
            if(FashionVisualFeatures.SHAPE_DIMENSIONS.contains(p.dimensionCode())&&p.valueCode().equals(query.path("shape").path(p.dimensionCode()).asText()))
                ((com.fasterxml.jackson.databind.node.ObjectNode)next.path("shape")).remove(p.dimensionCode());
        }
        return new VisualTargetConditions(JSON.convertValue(next,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}));
    }
    public boolean appliesTo(String target) {
        String category=value("category");
        var alternatives=query.path("categories");
        if(alternatives.isArray()&&!alternatives.isEmpty()) {
            for(var c:alternatives)if(FashionAttributeCatalog.sameCategoryFamily(c.asText(),target))return true;
            return false;
        }
        return FashionAttributeCatalog.sameCategoryFamily(category,target);
    }
    public boolean accepts(FashionReferenceGarment g) {
        String category=value("category");
        var alternatives=query.path("categories");
        boolean categoryOk=FashionAttributeCatalog.categoryMatches(category,g.categoryCode(),g.subCategoryCode());
        if(alternatives.isArray()&&!alternatives.isEmpty()) {
            categoryOk=false;for(var c:alternatives)if(FashionAttributeCatalog.categoryMatches(c.asText(),g.categoryCode(),g.subCategoryCode()))categoryOk=true;
        }
        if(!categoryOk||!FashionVisualFeatures.paletteAccepts(value("palette"),g.colorPrimary(),FashionVisualFeatures.colorEvidence(g.attributesJson())))return false;
        for(String key:List.of("color","fit","style","pattern","appearance")) {
            String v=value(key);if(v.isBlank())continue;
            if("color".equals(key)){if(!FashionColorTaxonomy.matches(v,g.colorPrimary()))return false;continue;}
            if(!values(g,dimension(key)).contains(v))return false;
        }
        for(var it=query.path("shape").fields();it.hasNext();) {
            var e=it.next();if(!values(g,e.getKey()).contains(e.getValue().asText()))return false;
        }
        for(var it=query.path("excluded").fields();it.hasNext();) {
            var e=it.next();
            if(Set.of("COLOR","COLOR_TONE").contains(e.getKey())&&!e.getValue().isEmpty()
                    &&Set.of("","UNKNOWN","UNSPECIFIED").contains(g.colorPrimary()))return false;
            for(var v:e.getValue())if("COLOR".equals(e.getKey())
                ? values(g,e.getKey()).stream().anyMatch(color->FashionVisualFeatures.excludedColorMatches(v.asText(),color))
                : values(g,e.getKey()).contains(v.asText()))return false;
        }
        return true;
    }
    public boolean accepts(FashionExternalCandidate c) {
        String category=value("category");
        var allowed=query.path("categories");boolean matches=FashionAttributeCatalog.categoryMatches(category,c.categoryCode(),c.subCategoryCode());
        if(allowed.isArray()&&!allowed.isEmpty()) {
            matches=false;for(var v:allowed)if(FashionAttributeCatalog.categoryMatches(v.asText(),c.categoryCode(),c.subCategoryCode()))matches=true;
        }
        if(!matches||!FashionVisualFeatures.paletteAccepts(value("palette"),c.colorPrimary(),c.visualColorEvidence()))return false;
        var exclusions=new LinkedHashMap<String,List<String>>();
        query.path("excluded").fields().forEachRemaining(e->{var values=new ArrayList<String>();e.getValue().forEach(v->values.add(v.asText()));exclusions.put(e.getKey(),values);});
        var shape=new LinkedHashMap<String,String>();query.path("shape").fields().forEachRemaining(e->shape.put(e.getKey(),e.getValue().asText()));
        return new FashionCompanionFilters(value("color"),value("fit"),value("style"),value("pattern"),value("appearance"),exclusions,shape).accepts(c);
    }
    private static String dimension(String key) {return switch(key){case "appearance"->"FABRIC_APPEARANCE";default->key.toUpperCase(Locale.ROOT);};}
    private static Set<String> values(FashionReferenceGarment g,String dimension) {
        String scalar=switch(dimension){case "COLOR"->g.colorPrimary();case "COLOR_TONE"->FashionVisualFeatures.colorTone(g.colorPrimary());
            case "FIT"->g.fitCode();case "PATTERN"->g.patternCode();case "LENGTH","SLEEVE","LEG_SHAPE","SILHOUETTE"->FashionVisualFeatures.shape(g).getOrDefault(dimension,"");default->"";};
        var values=new HashSet<String>();if(scalar!=null&&!scalar.isBlank())values.add(scalar);
        if("STYLE".equals(dimension)&&g.styleTags()!=null)values.addAll(g.styleTags());
        if("COLOR".equals(dimension))values.addAll(FashionColorPolicy.secondaryColors(g));
        if("FABRIC_APPEARANCE".equals(dimension))values.addAll(FashionVisualFeatures.appearance(g.attributesJson()));
        return values;
    }
    public double preferenceBonus(FashionExternalCandidate c) {
        var preferences=query.path("preferred");if(!preferences.isObject()||preferences.isEmpty())return 0;
        int matches=0;
        for(var it=preferences.fields();it.hasNext();) {
            var e=it.next();String value=e.getValue().asText();
            boolean match=switch(e.getKey()) {
                case "COLOR"->value.equals(c.colorPrimary())||c.secondaryColors().contains(value);
                case "COLOR_TONE"->value.equals(FashionVisualFeatures.colorTone(c.colorPrimary()));
                case "FIT"->value.equals(c.fitCode());case "STYLE"->c.styleTags().contains(value);
                case "PATTERN"->value.equals(c.patternCode());case "FABRIC_APPEARANCE"->c.fabricAppearanceTags().contains(value);
                case "LENGTH","SLEEVE","LEG_SHAPE","SILHOUETTE"->value.equals(c.visibleShapeFacts().get(e.getKey()));default->false;
            };if(match)matches++;
        }
        return .12*matches/preferences.size();
    }
}
