package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.ImageFallbackProperties;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The media API uses a resolution tier and aspect ratio, rather than OpenAI pixel sizes. */
final class SeedreamImageParameters {
    private static final List<String> RATIOS=List.of("1:1","4:3","3:4","16:9","9:16","3:2","2:3","21:9");
    private SeedreamImageParameters() { }

    static boolean supports(String model){return model!=null&&model.startsWith("doubao-seedream-");}

    static Map<String,Object> create(ImageFallbackProperties settings,String frame,List<String> references){
        if(settings.getMediaSize()==null||!Set.of("1K","1.5K","2K").contains(settings.getMediaSize()))
            throw new IllegalArgumentException("Unsupported Seedream resolution tier");
        if(settings.getOutputFormat()==null||!Set.of("jpeg","png").contains(settings.getOutputFormat()))
            throw new IllegalArgumentException("Unsupported Seedream image format");
        if(references.size()>10)throw new IllegalArgumentException("Seedream accepts at most ten references");
        var params=new LinkedHashMap<String,Object>();
        if(!references.isEmpty())params.put("images",List.copyOf(references));
        params.put("size",settings.getMediaSize());
        params.put("aspect_ratio",aspectRatio(frame));
        params.put("output_format",settings.getOutputFormat());
        return params;
    }

    static String aspectRatio(String frame){
        if(frame==null||frame.equals("auto"))return "1:1";
        if(RATIOS.contains(frame))return frame;
        String[] dimensions=frame.split("x",-1);
        if(dimensions.length!=2)throw new IllegalArgumentException("Invalid image frame");
        double width=Double.parseDouble(dimensions[0]),height=Double.parseDouble(dimensions[1]);
        if(!Double.isFinite(width)||!Double.isFinite(height)||width<=0||height<=0)
            throw new IllegalArgumentException("Invalid image frame dimensions");
        double ratio=width/height;
        return RATIOS.stream().min(java.util.Comparator.comparingDouble(value->{
            String[] parts=value.split(":");
            return Math.abs(Math.log(ratio/(Double.parseDouble(parts[0])/Double.parseDouble(parts[1]))));
        })).orElseThrow();
    }
}
