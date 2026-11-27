package com.example.ykdsummer.storefront;

import com.example.ykdsummer.fashion.domain.*;
import java.util.*;

/** Name-reference swatches from catalog facts and saved target provenance, never invented pixel measurements. */
public final class StorefrontCandidateColors {
    private StorefrontCandidateColors(){}
    public record Swatch(String code,String label,String hex,String role){}
    public record View(List<Swatch> swatches,Swatch target){public View{swatches=List.copyOf(swatches);}}
    public static View of(FashionExternalCandidate c){
        var colors=new LinkedHashMap<String,Swatch>();var primary=swatch(c.colorPrimary(),"PRIMARY");if(primary!=null)colors.put(primary.code(),primary);
        for(var value:c.secondaryColors()){var secondary=swatch(value,"SECONDARY");if(secondary!=null&&colors.size()<4)colors.putIfAbsent(secondary.code(),secondary);}
        var match=c.colorMatch();var target=match!=null&&!"UNSPECIFIED".equals(match.mode())?swatch(match.targetColor(),"TARGET"):null;
        return new View(List.copyOf(colors.values()),target);
    }
    static Swatch swatch(String value,String role){
        String code=FashionColorTaxonomy.code(value).replace("EXACT:",""),hex=FashionColorTaxonomy.hex(code),label=FashionColorTaxonomy.label(code);
        if(hex.isBlank()&&code.matches("#[0-9A-Fa-f]{6}")){hex=code;label="自定义色 "+code;}
        return hex.isBlank()?null:new Swatch(code,label,hex,role);
    }
}
