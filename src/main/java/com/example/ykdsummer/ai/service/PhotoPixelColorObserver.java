package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.fashion.application.FashionOriginalColorSampler;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.*;
import java.math.BigDecimal;
import java.util.*;

/** Bounded raw-pixel observation and conservative arbitration; no generated-image inputs. */
public final class PhotoPixelColorObserver {
    public static final String VERSION="photo-region-arbitration-v2";
    private static final ObjectMapper JSON=new ObjectMapper();
    private PhotoPixelColorObserver(){}
    public static List<TemporaryGarmentImageAnalyzer.Garment> checkOverlaps(List<TemporaryGarmentImageAnalyzer.Garment> garments){
        var result=new ArrayList<TemporaryGarmentImageAnalyzer.Garment>();
        for(var g:garments){var e=g.evidence();boolean contaminated=false;
            if(e!=null&&!"IGNORED".equals(e.state())&&validRegion(e.polygon(),false)&&!Set.of("USER_CONFIRMED","USER_IGNORED").contains(e.effectiveSource()))for(var other:garments){
                if(other==g||other.evidence()==null||"IGNORED".equals(other.evidence().state())||!validRegion(other.evidence().polygon(),false))continue;
                var a=path(e.polygon());var b=path(other.evidence().polygon());int own=0,both=0;
                for(int y=0;y<32;y++)for(int x=0;x<32;x++){double px=(x+.5)/32,py=(y+.5)/32;if(a.contains(px,py)){own++;if(b.contains(px,py))both++;}}
                if(own>0&&both/(double)own>.35){contaminated=true;break;}
            }
            if(contaminated){var fields=new LinkedHashSet<>(e.confirmationFields());fields.add("COLOR");e=e.revised(e.polygon(),e.regionSource(),e.pixels(),"NEEDS_CONFIRMATION","不同衣物的取色区域重叠，局部颜色暂不能核实；可直接确认实际颜色","UNRESOLVED",List.copyOf(fields));g=new TemporaryGarmentImageAnalyzer.Garment(g.anchorId(),g.category(),g.color(),g.pattern(),g.visibleDescription(),g.region(),g.confidence(),g.fit(),g.fitConfidence(),e);}result.add(g);
        }return List.copyOf(result);
    }
    private static java.awt.geom.Path2D path(List<List<Double>> points){var path=new java.awt.geom.Path2D.Double();for(int n=0;n<points.size();n++){var p=points.get(n);if(n==0)path.moveTo(p.get(0),p.get(1));else path.lineTo(p.get(0),p.get(1));}path.closePath();return path;}
    public static boolean validRegion(List<List<Double>> points,boolean human) {
        if(points==null||points.size()<3||points.size()>40)return false;
        for(var p:points)if(p==null||p.size()!=2||p.stream().anyMatch(v->v==null||!Double.isFinite(v)||v<0||v>1))return false;
        double area=0;
        for(int i=0;i<points.size();i++){
            var p=points.get(i);var q=points.get((i+1)%points.size());
            if(p==null||p.size()!=2||q==null||q.size()!=2||p.stream().anyMatch(v->v==null||!Double.isFinite(v)||v<0||v>1))return false;
            area+=p.get(0)*q.get(1)-q.get(0)*p.get(1);
        }
        area=Math.abs(area)/2;if(area<.002||area>(human?.95:.55))return false;
        for(int i=0;i<points.size();i++)for(int j=i+2;j<points.size();j++){
            if(i==0&&j==points.size()-1)continue;
            var a=points.get(i);var b=points.get((i+1)%points.size());var c=points.get(j);var d=points.get((j+1)%points.size());
            if(java.awt.geom.Line2D.linesIntersect(a.get(0),a.get(1),b.get(0),b.get(1),c.get(0),c.get(1),d.get(0),d.get(1)))return false;
        }
        return true;
    }
    public static TemporaryGarmentImageAnalyzer.Garment observe(byte[] bytes,String sha,TemporaryGarmentImageAnalyzer.Garment g,boolean human) {
        var e=g.evidence();if(e==null)return g;
        JsonNode pixels=JSON.createObjectNode();String state="NEEDS_CONFIRMATION",reason="取色区域不足以核实颜色，可直接确认实际主色",color=g.color(),source="UNRESOLVED";
        if(sha!=null&&sha.matches("[0-9a-f]{64}")&&validRegion(e.polygon(),human)){
            var attrs=JSON.createObjectNode();attrs.putObject("colors").put("primaryCode","UNKNOWN").putArray("secondaryCodes");
            attrs.putObject("colorSampling").set("polygon",JSON.valueToTree(e.polygon()));
            pixels=FashionOriginalColorSampler.observeValidatedRegion(bytes,sha,attrs,human?"USER_SELECTED_REGION":"MODEL_PROPOSED_REGION").path("colorProfile");
            String nearest=pixels.path("observedNearestCode").asText();String hex=pixels.path("primaryHex").asText();
            double dominance=pixels.path("distribution").path(0).path("ratio").asDouble();
            var familyRatios=new HashMap<String,Double>();
            for(var part:pixels.path("distribution"))if(part.path("hex").asText().matches("#[0-9a-fA-F]{6}")){
                String h=part.path("hex").asText();FashionColorTaxonomy.shades().entrySet().stream().min(Comparator.comparingDouble(s->FashionColorDistance.deltaE(h,s.getValue().hex()))).ifPresent(s->familyRatios.merge(s.getValue().family(),part.path("ratio").asDouble(),Double::sum));
            }
            var significantFamilies=new HashSet<String>();familyRatios.forEach((family,ratio)->{if(ratio>=.12)significantFamilies.add(family);});
            var paletteFamilies=new HashSet<String>();if(FashionColorTaxonomy.recognized(e.visionPrimaryColor()))paletteFamilies.add(FashionColorTaxonomy.family(e.visionPrimaryColor()));e.visionSecondaryColors().forEach(c->paletteFamilies.add(FashionColorTaxonomy.family(c)));
            boolean patterned=Set.of("STRIPED","CHECKED","PLAID","PRINTED").contains(g.pattern());
            boolean colorReliable=e.colorConfidence()!=null&&e.colorConfidence().compareTo(new BigDecimal(".70"))>=0;
            double paletteSupport=familyRatios.entrySet().stream().filter(p->paletteFamilies.contains(p.getKey())).mapToDouble(Map.Entry::getValue).sum();
            if(pixels.path("sampleCount").asInt()>=64&&!"UNUSABLE".equals(pixels.path("status").asText())&&hex.matches("#[0-9a-fA-F]{6}")&&dominance>=.35){
                // An inner-fabric patch observes only part of a striped/printed garment.
                // Local black is compatible with a black/white/red shirt, not a contradiction of MULTICOLOR.
                if(colorReliable&&(patterned||"MULTICOLOR".equals(color))&&!paletteFamilies.isEmpty()&&paletteSupport>=.70&&paletteFamilies.contains(FashionColorTaxonomy.family(nearest))){
                    state="READY";if(FashionColorTaxonomy.recognized(e.visionPrimaryColor()))color=e.visionPrimaryColor();
                    source="VISION_WITH_PARTIAL_PIXEL_SUPPORT";reason="局部取色与衣物主色或辅色相符；保留条纹/图案颜色，不将局部主色当作整件衣物唯一颜色";
                }else if(colorReliable&&"MULTICOLOR".equals(color)&&paletteFamilies.isEmpty()&&(significantFamilies.size()>1||patterned)){state="READY";source="VISION_WITH_PARTIAL_PIXEL_SUPPORT";reason="局部取色与多色图案可同时成立；保留多色与图案，辅色尚非完整像素核验";}
                else if(FashionColorTaxonomy.recognized(color)&&FashionColorTaxonomy.family(color).equals(FashionColorTaxonomy.family(nearest))
                    &&significantFamilies.size()<=1&&e.colorConfidence()!=null&&e.colorConfidence().compareTo(new BigDecimal("0.70"))>=0){
                    double distance=FashionColorDistance.deltaE(FashionColorTaxonomy.hex(color),hex);
                    if(color.equals(FashionColorTaxonomy.family(color))){state="READY";reason=distance<=8?"模型与原图区域颜色一致":"模型与原图同为"+FashionColorTaxonomy.label(color)+"色族，深浅或细色调有差异；可更正";}
                    else if(distance<=8){state="READY";reason="模型与原图区域颜色一致";}
                    else if(distance<=18){state="READY";color=FashionColorTaxonomy.family(color);reason="细色调有差异，按"+FashionColorTaxonomy.label(color)+"色族理解；可更正";}
                    else reason="同色族但细色调差异较大，请确认";
                }else reason="模型与局部取色不一致，可能是取色区域或光照影响；请确认实际主色";
            }else reason="局部取色不足以核实颜色；可直接确认实际主色，或更正区域、补拍";
        }
        if(pixels instanceof com.fasterxml.jackson.databind.node.ObjectNode object)object.put("arbitrationVersion",VERSION);
        var fields=new ArrayList<String>();if(!"READY".equals(state))fields.add("COLOR");
        if("UNKNOWN".equals(g.category())||e.categoryConfidence()==null||e.categoryConfidence().compareTo(new BigDecimal("0.85"))<0){state="NEEDS_CONFIRMATION";fields.add("CATEGORY");reason=(fields.contains("COLOR")?reason+"；":"")+"衣物品类不确定，请只确认品类";}
        if("READY".equals(state)&&"UNRESOLVED".equals(source))source="VISION_AND_ORIGINAL_PIXELS";if(!"READY".equals(state))source="UNRESOLVED";
        var evidence=e.revised(e.polygon(),human?"USER_SELECTED_REGION":e.regionSource(),pixels,state,reason,source,fields);
        boolean fitReliable=g.fitConfidence()!=null&&g.fitConfidence().compareTo(new BigDecimal("0.60"))>=0;
        return new TemporaryGarmentImageAnalyzer.Garment(g.anchorId(),g.category(),color,g.pattern(),g.visibleDescription(),g.region(),e.categoryConfidence(),fitReliable?g.fit():"UNKNOWN",fitReliable?g.fitConfidence():BigDecimal.ZERO,evidence);
    }
}
