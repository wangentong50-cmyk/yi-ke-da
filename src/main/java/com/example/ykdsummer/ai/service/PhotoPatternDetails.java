package com.example.ykdsummer.ai.service;

import com.fasterxml.jackson.databind.*;
import java.util.*;

/** Independent visual observations; primary-color confirmation never erases these details. */
public final class PhotoPatternDetails {
    private PhotoPatternDetails(){}
    public static JsonNode read(JsonNode supplied,String basePattern){
        var out=new ObjectMapper().createObjectNode();out.put("basePattern",basePattern);
        if(supplied==null||!supplied.isObject())return out;
        for(var entry:Map.of("direction",Set.of("HORIZONTAL","VERTICAL","DIAGONAL","MIXED","UNKNOWN"),"density",Set.of("FINE","MEDIUM","BOLD","UNKNOWN")).entrySet()){
            String value=supplied.path(entry.getKey()).asText("UNKNOWN");out.put(entry.getKey(),entry.getValue().contains(value)?value:"UNKNOWN");
        }
        var overlays=out.putArray("overlayPatterns");for(var n:supplied.path("overlayPatterns"))if(Set.of("PRINTED","LOGO","GRAPHIC","EMBROIDERED").contains(n.asText())&&overlays.size()<4)overlays.add(n.asText());
        String visible=supplied.path("overlayDescription").asText("").replaceAll("[\\p{Cntrl}]"," ").strip();out.put("overlayDescription",visible.substring(0,Math.min(visible.length(),96)));
        double confidence=supplied.path("confidence").asDouble(0);out.put("confidence",Double.isFinite(confidence)&&confidence>=0&&confidence<=1?confidence:0);
        out.put("source","INITIAL_VISION");return out;
    }
    public static String describe(JsonNode details){
        if(details==null||details.path("confidence").asDouble()<.7)return "";
        String direction=switch(details.path("direction").asText()){case "HORIZONTAL"->"横向";case "VERTICAL"->"纵向";case "DIAGONAL"->"斜向";default->"";};
        String density=switch(details.path("density").asText()){case "FINE"->"细";case "BOLD"->"粗";default->"";};
        var parts=new ArrayList<String>();if("STRIPED".equals(details.path("basePattern").asText())&&!direction.isEmpty())parts.add(direction+density+"条纹");
        if(!details.path("overlayPatterns").isEmpty())parts.add("叠加图案："+details.path("overlayDescription").asText("可见印花"));
        return String.join("，",parts);
    }
}
