package com.example.ykdsummer.ai.service;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.util.Map;

/** Decode and bounded quality signals, not a claim that flat fabric is necessarily blurred. */
public final class PhotoImageQuality {
    private PhotoImageQuality(){}
    public static Map<String,Object> inspect(byte[] bytes){
        if(bytes==null||bytes.length==0||bytes.length>20_000_000)return Map.of("usable",false,"reason","原图为空或过大");
        try(var input=ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))){var readers=ImageIO.getImageReaders(input);if(!readers.hasNext())return Map.of("usable",false,"reason","原图无法解码");var reader=readers.next();try{reader.setInput(input);int w=reader.getWidth(0),h=reader.getHeight(0);if(w<32||h<32||(long)w*h>16_000_000)return Map.of("usable",false,"reason","原图尺寸不足或超过取色预算","width",w,"height",h);return Map.of("usable",true,"width",w,"height",h,"sha256",LocalImageAssetStore.sha256(bytes));}finally{reader.dispose();}}
        catch(Exception invalid){return Map.of("usable",false,"reason","原图无法解码");}
    }
}
