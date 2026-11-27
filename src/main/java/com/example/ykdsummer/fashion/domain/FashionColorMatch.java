package com.example.ykdsummer.fashion.domain;

/** Backend-issued match provenance, retained through ranking and stored selection snapshots. */
public record FashionColorMatch(String mode,String targetColor,String actualColor,String basis,
        Double deltaE2000,String difference,String policyVersion) {
    public FashionColorMatch {
        mode=mode==null?"UNSPECIFIED":mode;targetColor=targetColor==null?"":targetColor;actualColor=actualColor==null?"":actualColor;
        basis=basis==null?"":basis;difference=difference==null?"":difference;policyVersion=policyVersion==null?"":policyVersion;
        if(!java.util.Set.of("UNSPECIFIED","EXACT","INTERPRETED","APPROXIMATE","SAME_FAMILY","SECONDARY").contains(mode)
            ||deltaE2000!=null&&(!Double.isFinite(deltaE2000)||deltaE2000<0))throw new IllegalArgumentException("Invalid color match evidence");
    }
    public static FashionColorMatch unspecified(){return new FashionColorMatch("UNSPECIFIED","","","",null,"",FashionColorTaxonomy.version());}
    public static FashionColorMatch exact(String target,String actual){return new FashionColorMatch("EXACT",target,actual,"CATALOG_LABEL",null,"",FashionColorTaxonomy.version());}
    public boolean approximate(){return java.util.Set.of("INTERPRETED","APPROXIMATE","SAME_FAMILY","SECONDARY").contains(mode);}
    public int priority(){return switch(mode){case "EXACT","UNSPECIFIED"->0;case "INTERPRETED"->1;case "APPROXIMATE"->2;case "SAME_FAMILY"->3;default->4;};}
    public static java.util.Comparator<FashionExternalCandidate> ordering(){return java.util.Comparator
        .comparingInt((FashionExternalCandidate c)->c.colorMatch().priority())
        .thenComparingDouble(c->c.colorMatch().deltaE2000()==null?0:c.colorMatch().deltaE2000());}
    public boolean forTarget(String target){return approximate()&&FashionColorTaxonomy.version().equals(policyVersion)
            &&FashionColorTaxonomy.code(target).equals(FashionColorTaxonomy.code(targetColor));}
}
