package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.awt.geom.Path2D;
import java.io.ByteArrayInputStream;
import java.util.*;
import javax.imageio.ImageIO;

/** Observes only explicitly approved original-pixel polygons; generated cutouts are never sampled. */
public final class FashionOriginalColorSampler {
    private FashionOriginalColorSampler() { }
    public static ObjectNode observe(byte[] original,String sha256,JsonNode garment) {
        ObjectNode result=((ObjectNode)garment).deepCopy();
        JsonNode sampling=garment.path("colorSampling");
        if(!sampling.path("regionApproved").asBoolean(false))return result;
        return observeValidatedRegion(original,sha256,garment,"HUMAN_APPROVED_REGION");
    }
    /** Caller must validate the proposed region; its provenance never implies human approval. */
    public static ObjectNode observeValidatedRegion(byte[] original,String sha256,JsonNode garment,String regionSource) {
        ObjectNode result=((ObjectNode)garment).deepCopy();
        JsonNode sampling=garment.path("colorSampling");
        ObjectNode profile=result.putObject("colorProfile");
        profile.put("regionSource",regionSource);
        profile.put("status","UNUSABLE").put("sourceType","ORIGINAL_REGION_PIXELS").put("colorSpace","sRGB_D65")
            .put("sourceSha256",sha256).put("taxonomyVersion",FashionColorTaxonomy.version())
            .put("algorithmVersion","original-polygon-histogram-v1").put("secondaryCoverage","PARTIAL");
        try {
            JsonNode points=sampling.path("polygon");
            if(!points.isArray()||points.size()<3||points.size()>100||original==null||original.length>20_000_000
                ||sha256==null||!sha256.matches("[0-9a-f]{64}"))return result;
            Path2D polygon=new Path2D.Double();
            for(int i=0;i<points.size();i++){
                JsonNode point=points.get(i);if(!point.isArray()||point.size()!=2||!point.get(0).isNumber()||!point.get(1).isNumber())return result;
                double x=point.get(0).asDouble(),y=point.get(1).asDouble();
                if(!Double.isFinite(x)||!Double.isFinite(y)||x<0||x>1||y<0||y>1)return result;
                if(i==0)polygon.moveTo(x,y);else polygon.lineTo(x,y);
            }
            polygon.closePath();
            try(var input=ImageIO.createImageInputStream(new ByteArrayInputStream(original))) {
                var readers=ImageIO.getImageReaders(input);if(!readers.hasNext())return result;
                var reader=readers.next();
                try {
                    reader.setInput(input);int width=reader.getWidth(0),height=reader.getHeight(0);
                    if(width<8||height<8||(long)width*height>16_000_000)return result;
                    var image=reader.read(0);var bins=new LinkedHashMap<Integer,long[]>();int total=0,clipped=0;
                    int stride=Math.max(1,(int)Math.ceil(Math.sqrt((long)width*height/20000d)));
                    for(int y=0;y<height;y+=stride)for(int x=0;x<width;x+=stride){
                        if(!polygon.contains((x+.5)/width,(y+.5)/height))continue;
                        int argb=image.getRGB(x,y);if((argb>>>24)<250)continue;
                        int r=(argb>>16)&255,g=(argb>>8)&255,b=argb&255;
                        int key=((r/16)<<8)|((g/16)<<4)|(b/16);
                        long[] bin=bins.computeIfAbsent(key,k->new long[4]);bin[0]++;bin[1]+=r;bin[2]+=g;bin[3]+=b;total++;
                        if(r>=253&&g>=253&&b>=253||r<=2&&g<=2&&b<=2)clipped++;
                    }
                    if(total<64)return result;
                    profile.put("sampleCount",total).put("clippedRatio",clipped/(double)total);
                    profile.set("originalPolygon",points.deepCopy());
                    if(clipped/(double)total>.8)return result;
                    List<long[]> groups=new ArrayList<>();
                    for(var bin:bins.values().stream().sorted(Comparator.comparingLong((long[] v)->v[0]).reversed()).toList()) {
                        long[] same=groups.stream().filter(v->FashionColorDistance.deltaE(hex(v),hex(bin))<5).findFirst().orElse(null);
                        if(same==null)groups.add(bin.clone());else for(int k=0;k<4;k++)same[k]+=bin[k];
                    }
                    groups.sort(Comparator.comparingLong((long[] v)->v[0]).reversed());
                    String primary=hex(groups.getFirst());profile.put("primaryHex",primary);
                    String declared=FashionColorTaxonomy.code(garment.path("colors").path("primaryCode").asText());
                    var closest=FashionColorTaxonomy.shades().entrySet().stream()
                        .min(Comparator.comparingDouble(e->FashionColorDistance.deltaE(primary,e.getValue().hex()))).orElseThrow();
                    double nearestDistance=FashionColorDistance.deltaE(primary,closest.getValue().hex());
                    var nearestColors=profile.putArray("nearestColors");
                    FashionColorTaxonomy.shades().entrySet().stream().sorted(Comparator.comparingDouble(e->FashionColorDistance.deltaE(primary,e.getValue().hex()))).limit(3).forEach(e->nearestColors.addObject().put("code",e.getKey()).put("family",e.getValue().family()).put("deltaE",FashionColorDistance.deltaE(primary,e.getValue().hex())));
                    profile.put("nearestDeltaE",nearestDistance).put("nearestMargin",nearestColors.size()>1?nearestColors.get(1).path("deltaE").asDouble()-nearestDistance:0d);
                    double declaredFamilyDistance=FashionColorTaxonomy.shades().values().stream()
                        .filter(s->s.family().equals(FashionColorTaxonomy.family(declared)))
                        .mapToDouble(s->FashionColorDistance.deltaE(primary,s.hex())).min().orElse(Double.POSITIVE_INFINITY);
                    boolean conflict=FashionColorTaxonomy.recognized(declared)
                        &&!FashionColorTaxonomy.family(declared).equals(closest.getValue().family())
                        &&declaredFamilyDistance>nearestDistance+5;
                    profile.put("status",!FashionColorTaxonomy.recognized(declared)?"NEEDS_REVIEW":conflict?"CONFLICT":"ACCEPTED");
                    profile.put("observedNearestCode",closest.getKey());
                    boolean exactConfirmed="HUMAN_APPROVED_REGION".equals(regionSource)&&sampling.path("fineShadeConfirmed").asBoolean(false);
                    String precision=exactConfirmed?"SHADE_VERIFIED":declared.equals(FashionColorTaxonomy.family(declared))?"FAMILY_ONLY":declared.equals(closest.getKey())?"SHADE_VERIFIED":"UNCERTAIN";
                    profile.put("precision",precision).put("fineShadeConfirmed",exactConfirmed);
                    if("UNCERTAIN".equals(precision))profile.put("status","NEEDS_REVIEW");
                    // Completeness is an independent operator assertion; visibility alone cannot prove the back side.
                    profile.put("secondaryCoverage",sampling.path("completeVisiblePalette").asBoolean(false)?"COMPLETE":"PARTIAL");
                    var distribution=profile.putArray("distribution");
                    var extras=profile.putArray("extraSignificantColors");
                    var declaredColors=new HashSet<String>();declaredColors.add(declared);
                    garment.path("colors").path("secondaryCodes").forEach(c->declaredColors.add(FashionColorTaxonomy.code(c.asText())));
                    for(var group:groups){double ratio=group[0]/(double)total;String h=hex(group);
                        distribution.addObject().put("hex",h).put("ratio",ratio);
                        if(ratio<.08)continue;
                        String label=FashionColorTaxonomy.shades().entrySet().stream()
                            .min(Comparator.comparingDouble(e->FashionColorDistance.deltaE(h,e.getValue().hex()))).orElseThrow().getKey();
                        if(declaredColors.stream().noneMatch(c->FashionColorTaxonomy.matches(c,label)))extras.add(label);
                    }
                    return result;
                }finally{reader.dispose();}
            }
        }catch(Exception invalid){profile.put("failureCode","INVALID_ORIGINAL_COLOR_REGION");return result;}
    }
    private static String hex(long[] v){return String.format(Locale.ROOT,"#%02X%02X%02X",v[1]/v[0],v[2]/v[0],v[3]/v[0]);}
}
