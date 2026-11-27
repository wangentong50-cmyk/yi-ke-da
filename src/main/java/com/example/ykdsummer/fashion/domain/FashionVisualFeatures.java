package com.example.ykdsummer.fashion.domain;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;

/** Visible evidence only. Fabric composition and care labels are deliberately not aliases. */
public final class FashionVisualFeatures {
    /** A broad semantic BLUE exclusion includes its catalog shades; a specific shade stays specific. */
    public static boolean excludedColorMatches(String excluded, String actual) {
        return actual!=null&&FashionColorTaxonomy.matches(excluded,actual);
    }
    /** Personal negative color preferences concern the primary color, not prints or accents. */
    public static boolean preferenceColorMatches(FashionUserPreference p,String primary,List<String> secondary) {
        return "NEGATIVE".equals(p.polarity()) ? excludedColorMatches(p.valueCode(),primary)
                :p.valueCode().equals(primary)||secondary!=null&&secondary.contains(p.valueCode());
    }
    public static final Set<String> APPEARANCE = Set.of("MATTE", "GLOSSY", "COARSE_TEXTURE", "SMOOTH",
            "STRUCTURED", "DRAPED", "DENIM_LOOK", "KNIT_LOOK", "WOVEN_LOOK", "SLIGHT_GLOSS", "RIBBED", "SHEER_LOOK");
    public static final Set<String> SHAPE_DIMENSIONS=Set.of("LENGTH","SLEEVE","LEG_SHAPE","SILHOUETTE");
    public static final Set<String> DIMENSIONS = Set.of("COLOR", "COLOR_TONE", "FIT", "FIT_DIRECTION", "LENGTH","SLEEVE","LEG_SHAPE","SILHOUETTE", "STYLE", "PATTERN", "FABRIC_APPEARANCE");
    private static final ObjectMapper JSON = new ObjectMapper();
    private FashionVisualFeatures() { }
    public static List<String> appearance(String attributesJson) {
        try {
            var root = JSON.readTree(attributesJson);
            var node = root.path("fabricAppearanceTags");
            var values = new LinkedHashSet<String>();
            if(node.isArray()) {
                for (var item : node) if (APPEARANCE.contains(item.asText())) values.add(item.asText());
                return List.copyOf(values);
            }
            // Existing visual annotation has these three observable fields. Never read materialCodes,
            // thickness, breathability, stretch or maintenance here; uncertain evidence remains unknown.
            var uncertain=new HashSet<String>();root.path("uncertainFields").forEach(n->uncertain.add(n.asText()));
            var fabric=root.path("fabricProperties");
            if(!uncertain.contains("fabricProperties")&&!uncertain.contains("fabricProperties.texture")&&!uncertain.contains("texture"))
                for(var item:fabric.path("texture")) switch(item.asText()) {
                    case "DENIM_TEXTURE" -> values.add("DENIM_LOOK");case "KNITTED" -> values.add("KNIT_LOOK");
                    case "WOVEN" -> values.add("WOVEN_LOOK");case "SMOOTH" -> values.add("SMOOTH");case "RIBBED" -> values.add("RIBBED");
                    default -> { }
                }
            if(!uncertain.contains("fabricProperties")&&!uncertain.contains("fabricProperties.sheen")&&!uncertain.contains("sheen"))
                switch(fabric.path("sheen").asText()) {case "MATTE"->values.add("MATTE");case "GLOSSY","HIGH_SHEEN"->values.add("GLOSSY");case "SLIGHT_SHEEN"->values.add("SLIGHT_GLOSS");default->{}}
            if(!uncertain.contains("fabricProperties")&&!uncertain.contains("fabricProperties.drape")&&!uncertain.contains("drape"))
                switch(fabric.path("drape").asText()) {case "HIGH"->values.add("DRAPED");case "LOW"->values.add("STRUCTURED");default->{}}
            return List.copyOf(values);
        } catch (Exception invalid) { return List.of(); }
    }
    public static boolean matches(FashionReferenceGarment c, FashionUserPreference p) {
        if (!FashionPreferenceScope.applies(p.scopeType(), p.scopeCode(), c.categoryCode(), c.subCategoryCode())) return false;
        return switch (p.dimensionCode()) {
            case "COLOR" -> preferenceColorMatches(p,c.colorPrimary(),c.secondaryColors());
            case "COLOR_TONE" -> p.valueCode().equals(colorTone(c.colorPrimary()));
            case "FIT" -> p.valueCode().equals(c.fitCode());
            case "STYLE" -> c.styleTags().contains(p.valueCode());
            case "PATTERN" -> p.valueCode().equals(c.patternCode());
            case "FABRIC_APPEARANCE" -> appearance(c.attributesJson()).contains(p.valueCode());
            case "LENGTH","SLEEVE","LEG_SHAPE","SILHOUETTE" -> p.valueCode().equals(shape(c).get(p.dimensionCode()));
            default -> false;
        };
    }
    public static Map<String,String> shape(FashionReferenceGarment g) {
        var out=new LinkedHashMap<String,String>();
        // Historical source rows may have put a sleeve code in the length column.
        if(g.lengthCode()!=null)put(out,"LENGTH",FashionAttributeCatalog.observed("LENGTH",FashionAttributeCatalog.garmentCategory(g.categoryCode(),g.subCategoryCode()),g.lengthCode()));
        put(out,"SILHOUETTE",g.silhouetteCode());
        if("BOTTOM".equals(g.categoryCode()))put(out,"LEG_SHAPE",g.legShapeCode());
        else if(Set.of("TOP","OUTERWEAR").contains(g.categoryCode()))put(out,"SLEEVE",g.sleeveCode());
        return Map.copyOf(out);
    }
    /** Only clearly named light/dark palette codes; red/green alone cannot establish saturation. */
    public static String colorTone(String color) {
        if(color==null)return "";
        color=FashionColorTaxonomy.code(color);
        if(FashionColorTaxonomy.recognized(color)&&color.startsWith("DARK_"))return "DARK";
        if(FashionColorTaxonomy.recognized(color)&&color.startsWith("LIGHT_"))return "LIGHT";
        if(Set.of("BLACK","NAVY","DARK_BLUE","DARK_GRAY","CHARCOAL","DARK_BROWN").contains(color))return "DARK";
        if(Set.of("WHITE","OFF_WHITE","CREAM","IVORY","LIGHT_GRAY","LIGHT_GREY","LIGHT_BLUE","LIGHT_PINK").contains(color))return "LIGHT";
        return "";
    }
    /** Query palette intent, not a claim about measured brightness or saturation. Unknown hues never satisfy it. */
    public static boolean paletteAccepts(String palette,String color) {
        if(palette==null||palette.isBlank())return true;
        return switch(palette) {
            case "LIGHT","DARK" -> palette.equals(colorTone(color));
            case "LIVELY" -> color!=null&&Set.of("RED","ORANGE","YELLOW","PINK","SKY_BLUE","LIGHT_BLUE",
                    "LIGHT_YELLOW","LIGHT_GREEN","MINT_GREEN","CORAL","LIGHT_PINK").contains(color);
            default -> false;
        };
    }
    /** Reuse reviewed visual color evidence; never inspect names for words such as 'wine red'. */
    public static Map<String,Object> colorEvidence(String attributes) {
        if(!FashionColorPolicy.evidenceUsable(attributes))return Map.of();
        try {
            var root=JSON.readTree(attributes);if(root==null)return Map.of();
            for(var field:root.path("uncertainFields"))if(Set.of("colors","color","colors.primaryCode","colors.estimatedHex").contains(field.asText()))return Map.of();
            var confidence=root.path("confidence").path("color");String hex=root.path("colors").path("estimatedHex").asText();
            if(!confidence.isNumber()||confidence.asDouble()<.85||confidence.asDouble()>1||!hex.matches("#[0-9a-fA-F]{6}"))return Map.of();
            return Map.of("estimatedHex",hex,"confidence",confidence.asDouble(),"source","VISUAL_ANNOTATION_ESTIMATE");
        } catch(Exception unavailable){return Map.of();}
    }
    public static boolean paletteAccepts(String palette,String color,Map<String,Object> evidence) {
        if(!paletteAccepts(palette,color))return false;
        if(!"LIVELY".equals(palette))return true;
        if(evidence==null||!(evidence.get("estimatedHex") instanceof String hex)||!hex.matches("#[0-9a-fA-F]{6}")
                ||!(evidence.get("confidence") instanceof Number n)||n.doubleValue()<.85||n.doubleValue()>1)return false;
        int rgb=Integer.parseInt(hex.substring(1),16);
        double r=((rgb>>16)&255)/255.0,g=((rgb>>8)&255)/255.0,b=(rgb&255)/255.0;
        double maximum=Math.max(r,Math.max(g,b)),minimum=Math.min(r,Math.min(g,b));
        // Display-color estimate only: screen/camera illumination is not a physical fabric measurement.
        return maximum>=.72&&(maximum-minimum)/maximum>=.16;
    }
    private static void put(Map<String,String> map,String key,String value){if(value!=null&&!value.isBlank()&&!Set.of("UNKNOWN","UNSPECIFIED","NOT_APPLICABLE","NONE").contains(value))map.put(key,value);}
}
