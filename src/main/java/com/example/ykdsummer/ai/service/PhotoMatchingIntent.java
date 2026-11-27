package com.example.ykdsummer.ai.service;

import java.util.*;
import java.util.regex.Pattern;

/** Existing source garment selection is independent of the requested new garment's color. */
public final class PhotoMatchingIntent {
    public static final String QUESTION="你想保留照片中的上衣找下装，还是保留下装找上衣？";
    private static final Pattern TARGET=Pattern.compile("(?:搭配|配|找|推荐|换|挑|想要|需要)(?:[\\p{IsHan}A-Za-z\\s]{0,12}?)(上装|上衣|衬衫|T恤|下装|下衣|裤子|裤|半身裙|外套|大衣)",Pattern.CASE_INSENSITIVE);
    private PhotoMatchingIntent(){}
    public record Scope(boolean needsDirection,Set<String> categories){public Scope{categories=Set.copyOf(categories);}}
    public static String customerText(String prompt){String p=prompt==null?"":prompt;int marker=p.lastIndexOf("顾客补充：");return marker<0?p:p.substring(marker+"顾客补充：".length());}
    public static Scope resolve(String prompt){
        String text=customerText(prompt);
        if(text.contains("顾客进入了用我的衣服搭配"))return new Scope(true,Set.of());
        var sources=PhotoGarmentTargetSelector.sourceCategories(text);if(!sources.isEmpty())return new Scope(false,sources);
        if(text.contains("上衣搭下装")&&!text.contains("下装搭上衣"))return new Scope(false,Set.of("TOP"));
        if(text.contains("下装搭上衣")&&!text.contains("上衣搭下装"))return new Scope(false,Set.of("BOTTOM"));
        var targets=new LinkedHashSet<String>();var matcher=TARGET.matcher(text);while(matcher.find()){String word=matcher.group(1);targets.add(word.matches("上装|上衣|衬衫|(?i)T恤")?"TOP":word.matches("下装|下衣|裤子|裤|半身裙")?"BOTTOM":"OUTERWEAR");}
        if(targets.size()==1){String target=targets.iterator().next();return new Scope(false,target.equals("TOP")?Set.of("BOTTOM"):target.equals("BOTTOM")?Set.of("TOP"):Set.of("TOP","BOTTOM"));}
        if(text.matches("(?s).*(只识别|识别衣物|识别上传衣物|看看衣服|描述衣物).*"))return new Scope(false,Set.of("TOP","BOTTOM"));
        return new Scope(true,Set.of());
    }
    public static String directionPrompt(String original,String source){if(source==null||!Set.of("TOP","BOTTOM").contains(source))throw new IllegalArgumentException("请选择保留上衣或下装");return (original==null?"":original)+"\n顾客补充："+("TOP".equals(source)?"保留照片中的这件上衣，推荐下装来搭配":"保留照片中的这条裤子，推荐上装来搭配");}
    public static List<TemporaryGarmentImageAnalyzer.Garment> relevant(List<TemporaryGarmentImageAnalyzer.Garment> garments,Scope scope){return garments.stream().filter(g->scope.categories().contains(g.category())||"UNKNOWN".equals(g.category())).toList();}
    public static String visionInstruction(Scope scope){return "\nThis request uses ONLY source garment categories="+String.join(",",scope.categories())+". Identify only these garments. Do not list unrelated garments, shoes, bags, accessories, people or background, or the new garment the user wants to find. Return PARTIAL with garments:[] if the requested source garment is absent or cannot be located. Preserve pattern, primary/secondary colors, category uncertainty and fabric-region precision. Do not lower recognition confidence to satisfy scope. Summary must concern only the requested source garment.";}
}
