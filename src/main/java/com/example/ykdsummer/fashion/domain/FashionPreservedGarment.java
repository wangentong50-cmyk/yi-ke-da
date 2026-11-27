package com.example.ykdsummer.fashion.domain;

import java.util.Set;

/** A model-selected handle, not an authority to invent a garment or an asset owner. */
public record FashionPreservedGarment(String role,String origin,String id,String evidence) {
    public static final String OWN_PHOTO="OWN_PHOTO";
    public static final Set<String> ORIGINS=Set.of("QUOTED",OWN_PHOTO,"CATALOG","WARDROBE");
    public FashionPreservedGarment {
        role=role==null?"":role.strip().toUpperCase(java.util.Locale.ROOT);
        origin=origin==null?"":origin.strip().toUpperCase(java.util.Locale.ROOT);
        id=id==null?"":id.strip();evidence=evidence==null?"":evidence.strip();
        if(!Set.of("TOP","BOTTOM","OUTERWEAR").contains(role)||!ORIGINS.contains(origin)
                ||id.isBlank()||id.length()>200||evidence.length()>240)throw new IllegalArgumentException("Invalid preserved garment handle: origin must be one of "+new java.util.TreeSet<>(ORIGINS)+"; TEMPORARY_IMAGE is a search source, not a preserved origin");
    }
}
