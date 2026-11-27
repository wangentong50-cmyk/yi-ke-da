package com.example.ykdsummer.fashion.domain;

import java.util.*;

/** Shared wire contract for brightness, named shades and hue families. */
public final class ColorConditionSchema {
    public static final int MAX_CONDITIONS=24, MAX_INTERPRETATIONS=3;
    private ColorConditionSchema() { }
    public static Map<String,Object> schema() {
        return Map.of("anyOf",List.of(branch("TONE"),branch("SHADE"),branch("FAMILY")));
    }
    public static Map<String,Object> conditions() {
        return Map.of("type","array","items",schema(),"maxItems",MAX_CONDITIONS);
    }
    public static Set<String> families() {
        var values=new TreeSet<String>();FashionColorTaxonomy.shades().values().forEach(s->values.add(s.family()));return values;
    }
    private static Map<String,Object> values(Collection<String> values) { return Map.of("type","string","enum",List.copyOf(values)); }
    private static Map<String,Object> values(String... values) { return values(List.of(values)); }
    private static Map<String,Object> branch(String scope) {
        boolean tone=scope.equals("TONE");
        var properties=new LinkedHashMap<String,Object>();
        properties.put("category",values(new TreeSet<>(FashionAttributeCatalog.allowed("CATEGORY"))));
        properties.put("value",values(tone?List.of("LIGHT","DARK"):scope.equals("FAMILY")?families():new TreeSet<>(FashionColorTaxonomy.shades().keySet())));
        properties.put("operation",values("INCLUDE","EXCLUDE","REMOVE"));properties.put("strength",values("HARD","SOFT"));
        properties.put("matchScope",values(scope));properties.put("coverage",tone?values("PRIMARY"):values("PRIMARY","SIGNIFICANT_COLORS"));
        properties.put("lifetime",values("TARGET","JOURNEY"));properties.put("evidence",Map.of("type","string"));
        properties.put("requirement",values("PREFERRED","REQUIRED"));properties.put("relatedPenalty",Map.of("type","boolean"));
        properties.put("interpretedAlternatives",Map.of("type","array","items",values(new TreeSet<>(FashionColorTaxonomy.shades().keySet())),"maxItems",tone?0:MAX_INTERPRETATIONS));
        var interpretationFamilies=new TreeSet<>(families());interpretationFamilies.add("");
        properties.put("interpretationFamily",tone?values(""):values(interpretationFamilies));properties.put("anyOfGroup",Map.of("type","string"));
        return Map.of("type","object","properties",properties,"required",List.copyOf(properties.keySet()),"additionalProperties",false);
    }
}
