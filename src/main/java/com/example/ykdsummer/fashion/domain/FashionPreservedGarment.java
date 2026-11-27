package com.example.ykdsummer.fashion.domain;

import java.util.Set;

/** A model-selected handle, not an authority to invent a garment or an asset owner. */
public record FashionPreservedGarment(String role,String origin,String id,String evidence) {
    public static final String OWN_PHOTO="OWN_PHOTO";
    public static final Set<String> ORIGINS=Set.of("QUOTED",OWN_PHOTO,"CATALOG","WARDROBE");
    /** Only callers with an already owner/version-checked handle may use this binding. */
    public static com.fasterxml.jackson.databind.JsonNode bindConfirmed(com.fasterxml.jackson.databind.JsonNode proposal,String role,String origin,String id){
        if(!ORIGINS.contains(origin))throw new IllegalArgumentException("Unknown confirmed garment origin");
        var kept=proposal.path("constraints").path("preserved");
        if(kept.size()>1||kept.size()==1&&(!kept.path(0).path("id").asText().equals(id)||!kept.path(0).path("role").asText().equals(role)))
            throw new com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.PlanFieldException("constraints.preserved","CONFIRMED_GARMENT_HANDLE_MISMATCH","必须保留后台已确认的原衣物，不能更换句柄或部位");
        var copy=(com.fasterxml.jackson.databind.node.ObjectNode)proposal.deepCopy();var item=copy.withObject("constraints").putArray("preserved").addObject();
        item.put("role",role);item.put("origin",origin);item.put("id",id);item.put("evidence",kept.size()==1?kept.path(0).path("evidence").asText(""):"");return copy;
    }
    public FashionPreservedGarment {
        role=role==null?"":role.strip().toUpperCase(java.util.Locale.ROOT);
        origin=origin==null?"":origin.strip().toUpperCase(java.util.Locale.ROOT);
        id=id==null?"":id.strip();evidence=evidence==null?"":evidence.strip();
        if(!Set.of("TOP","BOTTOM","OUTERWEAR").contains(role)||!ORIGINS.contains(origin)
                ||id.isBlank()||id.length()>200||evidence.length()>240)throw new IllegalArgumentException("Invalid preserved garment handle: origin must be one of "+new java.util.TreeSet<>(ORIGINS)+"; TEMPORARY_IMAGE is a search source, not a preserved origin");
    }
}
