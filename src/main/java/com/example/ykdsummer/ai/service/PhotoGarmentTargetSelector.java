package com.example.ykdsummer.ai.service;

import java.util.*;
import java.util.regex.Pattern;

/** Scope the photo reference to an explicitly named source garment, never infer a target from color alone. */
public final class PhotoGarmentTargetSelector {
    private PhotoGarmentTargetSelector(){}
    private static final String COLORS=com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.shades().values().stream().map(s->Pattern.quote(s.label().replace("色",""))).sorted(java.util.Comparator.comparingInt(String::length).reversed()).collect(java.util.stream.Collectors.joining("|"));
    private static final Pattern SOURCE=Pattern.compile("(?:这个|这件|这条|这双|这身|这|该|我的|保留|用|给)(?:\\s|[的个件条双])*?((?:(?:"+COLORS+"|赤红|黑白|条纹|印花|格纹|宽松|修身|带图案)[色的\\s]*)*)(上衣|上装|衬衫|T恤|外套|大衣|夹克|裤子|下装|下衣|半身裙|连衣裙|鞋子|鞋|包)",Pattern.CASE_INSENSITIVE);
    public static Set<String> sourceCategories(String prompt){var result=new LinkedHashSet<String>();var m=SOURCE.matcher(prompt==null?"":prompt);while(m.find())result.add(category(m.group(2)));if(prompt!=null&&prompt.matches("(?s).*保留(?:照片中的)?(?:上衣|上装)(?:和|与|及)(?:裤子|下装|下衣).*"))result.addAll(Set.of("TOP","BOTTOM"));return Set.copyOf(result);}
    public static List<TemporaryGarmentImageAnalyzer.Garment> select(List<TemporaryGarmentImageAnalyzer.Garment> garments,String prompt){
        var matcher=SOURCE.matcher(prompt==null?"":prompt);var categories=new LinkedHashSet<String>();
        while(matcher.find())categories.add(category(matcher.group(2)));
        if(categories.size()!=1||garments.stream().noneMatch(g->categories.contains(g.category())))return garments;
        return garments.stream().map(g->{var e=g.evidence();if(e==null||categories.contains(g.category()))return g;
            e=e.revised(e.polygon(),e.regionSource(),e.pixels(),"IGNORED","本次只使用明确指定的衣物；其他衣物保留为观察","NOT_REQUESTED",List.of());
            return new TemporaryGarmentImageAnalyzer.Garment(g.anchorId(),g.category(),g.color(),g.pattern(),g.visibleDescription(),g.region(),g.confidence(),g.fit(),g.fitConfidence(),e);
        }).toList();
    }
    static Optional<String> sourceColor(TemporaryGarmentImageAnalyzer.Garment garment,String prompt){String text=prompt==null?"":prompt;if(SOURCE.matcher(text).results().filter(m->category(m.group(2)).equals(garment.category())).count()!=1)return Optional.empty();var matcher=SOURCE.matcher(text);while(matcher.find())if(category(matcher.group(2)).equals(garment.category())){String qualifier=matcher.group(1).replace("的","").strip();String direct=com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.code(qualifier);if(com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.recognized(direct))return Optional.of(direct);var named=com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.shades().entrySet().stream().filter(e->qualifier.contains(e.getValue().label().replace("色",""))).sorted(Comparator.comparingInt((Map.Entry<String,com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.Shade> e)->e.getValue().label().length()).reversed()).findFirst();if(named.isPresent()&&!qualifier.contains("黑白"))return Optional.of(named.get().getKey());}return Optional.empty();}
    static boolean hasFineSourceColor(TemporaryGarmentImageAnalyzer.Garment garment,String prompt){return sourceColor(garment,prompt).filter(c->!c.equals(com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.family(c))).isPresent();}
    private static String category(String text){return switch(text.toUpperCase(Locale.ROOT)){case "上衣","上装","衬衫","T恤"->"TOP";case "外套","大衣","夹克"->"OUTERWEAR";case "裤子","下装","下衣","半身裙"->"BOTTOM";case "连衣裙"->"ONE_PIECE";case "鞋子","鞋"->"SHOES";default->"BAG";};}
}
