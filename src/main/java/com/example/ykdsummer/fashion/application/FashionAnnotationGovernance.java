package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionPreferenceScope;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** Validates model proposals as data; unknown evidence is never promoted to a verified fact. */
public final class FashionAnnotationGovernance {
    public static final String VERSION="fashion-taxonomy-20261001-v1";
    private static final Map<String,String> PARENTS=new HashMap<>();
    static {
        for(String c:List.of("T_SHIRT","SHIRT","POLO","KNIT_TOP","BLOUSE","SWEATER","CARDIGAN","HOODIE","SWEATSHIRT","VEST","TANK_TOP","CAMISOLE","OVERSHIRT","LONG_SLEEVE_TOP","OTHER_TOP","UNKNOWN_TOP"))PARENTS.put(c,"TOP");
        for(String c:List.of("JACKET","DENIM_JACKET","LEATHER_JACKET","BLAZER","TRENCH_COAT","COAT","DOWN_JACKET","PUFFER_JACKET","WINDBREAKER","OTHER_OUTERWEAR","UNKNOWN_OUTERWEAR"))PARENTS.put(c,"OUTERWEAR");
        for(String c:List.of("PANTS","JEANS","SKIRT","CASUAL_PANTS","CARGO_PANTS","TROUSERS","SWEATPANTS","LEGGINGS","SHORTS","DENIM_SHORTS","OTHER_BOTTOM","UNKNOWN_BOTTOM"))PARENTS.put(c,"BOTTOM");
        PARENTS.put("DRESS","DRESS");PARENTS.put("JUMPSUIT","ONE_PIECE");
    }
    private FashionAnnotationGovernance(){}
    public static List<String> issues(JsonNode annotation) {
        List<String> issues=new ArrayList<>();
        if(annotation==null||!annotation.isObject())return List.of("INVALID_OBJECT");
        JsonNode garments=annotation.path("garments");
        if(!garments.isArray()||garments.isEmpty()||garments.size()>20)return List.of("INVALID_GARMENT_COUNT");
        int i=0;
        for(JsonNode g:garments) {
            i++;String parent=g.path("categoryCode").asText();
            if(Set.of("SHOES","ACCESSORY","ACCESSORIES","BAG").contains(parent))continue; // Retain raw annotation; not a supported recommendation slot.
            String subtype=FashionPreferenceScope.category(g.path("subCategoryCode").asText());
            if(!Set.of("TOP","BOTTOM","OUTERWEAR","DRESS","ONE_PIECE","UNKNOWN").contains(parent))issues.add(i+":INVALID_CATEGORY");
            if(subtype.isBlank()||subtype.equals("UNKNOWN"))issues.add(i+":UNKNOWN_SUBCATEGORY");
            else if(!PARENTS.containsKey(subtype))issues.add(i+":UNREVIEWED_SUBCATEGORY");
            else if(!PARENTS.get(subtype).equals(parent))issues.add(i+":CATEGORY_CONFLICT");
            JsonNode confidence=g.path("confidence");
            if(confidence.isNumber()&&(!Double.isFinite(confidence.asDouble())||confidence.asDouble()<0||confidence.asDouble()>1))issues.add(i+":INVALID_CONFIDENCE");
            // Composition, price and size require a primary source; visual model guesses cannot certify them.
            for(String field:List.of("composition","price","size"))if(g.hasNonNull(field)
                &&!Set.of("ERP","USER_CONFIRMED","SOURCE_TEXT").contains(g.path("fieldSources").path(field).asText()))issues.add(i+":UNVERIFIED_"+field.toUpperCase(Locale.ROOT));
        }
        return List.copyOf(issues);
    }
    public static Map<String,String> taxonomy(){return Map.copyOf(PARENTS);}
}
