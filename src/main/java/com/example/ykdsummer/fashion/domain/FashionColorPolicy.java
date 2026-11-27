package com.example.ykdsummer.fashion.domain;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;

/** Shared label matching and bounded, source-explicit approximate matching. */
public final class FashionColorPolicy {
    public static final String EVIDENCE_VERSION="catalog-primary-family-20261031-v1";
    private static final ObjectMapper JSON=new ObjectMapper();
    private FashionColorPolicy() { }
    public static boolean accepts(String target,FashionExternalCandidate c){return target==null||target.isBlank()
        ||FashionColorTaxonomy.matches(target,c.colorPrimary())||c.colorMatch()!=null&&c.colorMatch().forTarget(target)
        &&FashionColorTaxonomy.code(c.colorPrimary()).equals(FashionColorTaxonomy.code(c.colorMatch().actualColor()));}
    private static String json(String value){return value==null||value.isBlank()?"{}":value;}
    public static List<String> secondaryColors(FashionReferenceGarment g){
        var colors=new LinkedHashSet<String>();if(g.secondaryColors()!=null)colors.addAll(g.secondaryColors());
        colors.addAll(extraColors(g.attributesJson()));return List.copyOf(colors);
    }
    public static boolean evidenceUsable(String attributes){try{var p=JSON.readTree(json(attributes)).path("colorProfile");
        return p.isMissingNode()||"ACCEPTED".equals(p.path("status").asText());}catch(Exception e){return false;}}
    public static boolean strictEvidenceUsable(String attributes,boolean includeSecondary){try{
        var p=JSON.readTree(json(attributes)).path("colorProfile");
        return p.isObject()&&"ACCEPTED".equals(p.path("status").asText())
            &&(!includeSecondary||Set.of("COMPLETE","CONFIRMED_EMPTY").contains(p.path("secondaryCoverage").asText()));
        }catch(Exception invalid){return false;}}
    /** Broad primary families/tones need reliable catalog labels, not calibrated shade measurements. */
    public static boolean catalogPrimaryEvidenceUsable(String primary,String attributes){
        if(!FashionColorTaxonomy.recognized(primary))return false;
        try{
            var root=JSON.readTree(json(attributes));
            if(root==null||!root.isObject())return false;
            String recorded=root.path("colors").path("primaryCode").asText();
            if(!recorded.isBlank()&&!FashionColorTaxonomy.code(recorded).equals(FashionColorTaxonomy.code(primary)))return false;
            // An explicit pending/conflicting/rejected review always overrides legacy labels.
            if(root.has("colorProfile"))return strictEvidenceUsable(attributes,false);
            return !recorded.isBlank()&&!FashionVisualFeatures.colorEvidence(attributes).isEmpty();
        }catch(Exception invalid){return false;}
    }
    public static boolean fineEvidenceUsable(String target,String primary,String attributes){
        try {var p=JSON.readTree(json(attributes)).path("colorProfile");
            if(!FashionColorTaxonomy.family(target).equals(FashionColorTaxonomy.family(primary)))return true;
            if(FashionColorTaxonomy.shades().values().stream().filter(v->v.family().equals(FashionColorTaxonomy.family(target))).count()==1)return true;
            if("FAMILY_ONLY".equals(p.path("precision").asText()))return false;
            if(primary.equals(FashionColorTaxonomy.family(primary)) && !"SHADE_VERIFIED".equals(p.path("precision").asText()))return false;
            String observed=p.path("observedNearestCode").asText();
            return observed.isBlank()||FashionColorTaxonomy.matches("EXACT:"+primary,observed)||"SHADE_VERIFIED".equals(p.path("precision").asText());
        }catch(Exception invalid){return false;}
    }
    public static boolean negativeEvidenceUsable(String attributes){try{var root=JSON.readTree(json(attributes));var p=root.path("colorProfile");
        if(!evidenceUsable(attributes))return false;
        return !p.isMissingNode()&&Set.of("COMPLETE","CONFIRMED_EMPTY").contains(p.path("secondaryCoverage").asText());}catch(Exception e){return false;}}
    public static List<String> extraColors(String attributes){try{var out=new ArrayList<String>();JSON.readTree(json(attributes)).path("colorProfile").path("extraSignificantColors").forEach(v->out.add(v.asText()));return List.copyOf(out);}catch(Exception e){return List.of();}}
    public static Optional<FashionColorMatch> approximate(String target,String actual,String attributes,double maximumDeltaE){
        if(!Double.isFinite(maximumDeltaE)||maximumDeltaE<=0||maximumDeltaE>50)throw new IllegalArgumentException("Invalid color distance limit");
        if(!FashionColorTaxonomy.recognized(target)||!FashionColorTaxonomy.recognized(actual)
            ||FashionColorTaxonomy.matches(target,actual)||!FashionColorTaxonomy.comparableFamily(target,actual)||!strictEvidenceUsable(attributes,false))return Optional.empty();
        String hex=FashionColorTaxonomy.hex(actual),basis="PALETTE_REFERENCE";
        try {var root=JSON.readTree(json(attributes));var p=root.path("colorProfile");
            if("ACCEPTED".equals(p.path("status").asText())&&"ORIGINAL_REGION_PIXELS".equals(p.path("sourceType").asText())
                &&"sRGB_D65".equals(p.path("colorSpace").asText())&&p.path("primaryHex").asText().matches("#[0-9a-fA-F]{6}")){
                hex=p.path("primaryHex").asText();basis="ORIGINAL_REGION_PIXELS_TO_PALETTE_REFERENCE";
            } else if(!p.isMissingNode())return Optional.empty();
        }catch(Exception invalid){return Optional.empty();}
        double delta=FashionColorDistance.deltaE(FashionColorTaxonomy.hex(target),hex);
        if(delta>maximumDeltaE)return Optional.empty();
        String difference=FashionColorTaxonomy.label(actual)+"，与目标"+FashionColorTaxonomy.label(target)+"有差别";
        return Optional.of(new FashionColorMatch("APPROXIMATE",FashionColorTaxonomy.code(target),FashionColorTaxonomy.code(actual),basis,delta,difference,FashionColorTaxonomy.version()));
    }
}
