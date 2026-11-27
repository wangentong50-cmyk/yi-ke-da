package com.example.ykdsummer.fashion.domain;

import java.util.*;

/** Versioned business palette. Reference swatches describe names, not measured fabric colors. */
public final class FashionColorTaxonomy {
    public static final String VERSION="color-taxonomy-20261021-v2";
    public record Shade(String family,String hex,String label) { }
    private static final Map<String,Shade> SHADES=new LinkedHashMap<>();
    private static final Map<String,String> ALIASES=new HashMap<>();
    static {
        add("BLACK","BLACK","#252525","黑色","黑");
        add("WHITE","WHITE","#F4F3EF","白色","白");add("OFF_WHITE","WHITE","#EFE7D5","米白色","米白","IVORY");add("CREAM","WHITE","#F0E6C0","奶油白");
        add("GRAY","GRAY","#888888","灰色","灰","GREY");add("LIGHT_GRAY","GRAY","#C4C4C4","浅灰色","浅灰","LIGHT_GREY");add("DARK_GRAY","GRAY","#505050","深灰色","深灰");add("CHARCOAL","GRAY","#363B40","炭灰色","炭灰","碳灰色","碳灰");
        add("BLUE","BLUE","#386CC7","蓝色","蓝");add("NAVY","BLUE","#243653","藏蓝色","藏蓝","藏青","藏青色","深蓝色","深蓝","DARK_BLUE","NAVY_BLUE");
        add("LIGHT_BLUE","BLUE","#A4C8E4","浅蓝色","浅蓝");add("SKY_BLUE","BLUE","#76B9E1","天蓝色","天蓝");add("DENIM_BLUE","BLUE","#527799","牛仔蓝色","牛仔蓝");add("BLUE_GRAY","BLUE","#7F98AF","蓝灰色","蓝灰");
        add("ROYAL_BLUE","BLUE","#3463C9","宝蓝色","宝蓝");add("COBALT_BLUE","BLUE","#3256BA","钴蓝色");add("TEAL_BLUE","BLUE","#357F91","青蓝色","青蓝");
        add("CYAN","CYAN","#4C96AA","青色","青","青蓝绿");add("TURQUOISE","CYAN","#53B5B1","青绿色","青绿");
        add("RED","RED","#C93B3B","红色","红");add("BRIGHT_RED","RED","#E03335","大红色","大红","鲜红","鲜红色","赤红","赤红色","SCARLET");
        add("BURGUNDY","RED","#80394D","酒红色","酒红","WINE_RED","MAROON");add("DARK_RED","RED","#9B363A","深红色","深红","暗红色","暗红","DEEP_RED");
        add("PINK","PINK","#E995B1","粉色","粉","粉红","粉红色");add("LIGHT_PINK","PINK","#F1C7D1","浅粉色","浅粉");
        add("CHERRY_BLOSSOM_PINK","PINK","#F2BCC9","樱花粉","樱花粉色","SAKURA_PINK");add("DIAMOND_PINK","PINK","#E8C6D7","钻石粉","钻石粉色");
        add("DARK_PINK","PINK","#B85C83","深粉色","深粉","DEEP_PINK");add("DUSTY_PINK","PINK","#C79AA7","灰粉色","灰粉","藕粉","藕粉色");add("ROSE_PINK","PINK","#DB799C","玫瑰粉");
        add("YELLOW","YELLOW","#E7C348","黄色","黄");add("LIGHT_YELLOW","YELLOW","#EEDD9C","浅黄色","浅黄");add("MUSTARD","YELLOW","#BF9836","芥末黄");add("GOLD","YELLOW","#C5A24B","金色");
        add("GREEN","GREEN","#45865C","绿色","绿");add("LIGHT_GREEN","GREEN","#B0CC99","浅绿色","浅绿");add("MINT_GREEN","GREEN","#A2D2BC","薄荷绿","薄荷绿色");add("OLIVE","GREEN","#7B8053","橄榄绿");add("DARK_GREEN","GREEN","#335943","深绿色","深绿");add("TEAL","GREEN","#367A75","蓝绿色");
        add("PURPLE","PURPLE","#926DA4","紫色","紫");add("LIGHT_PURPLE","PURPLE","#C6B3DC","浅紫色","浅紫","淡紫色","薰衣草色","LAVENDER");add("DARK_PURPLE","PURPLE","#60416B","深紫色","深紫");
        add("ORANGE","ORANGE","#DE8945","橙色","橙");add("CORAL","ORANGE","#E99B8E","珊瑚色");
        add("BROWN","BROWN","#947257","棕色","棕","咖啡色","咖色","棕灰色","棕灰","灰棕色","灰棕");add("DARK_BROWN","BROWN","#604634","深棕色","深棕");add("CAMEL","BROWN","#BA9369","驼色");
        add("BEIGE","BEIGE","#D9CAB2","米色","米灰","米灰色");add("KHAKI","BEIGE","#BBAB82","卡其色","卡其");add("LIGHT_KHAKI","BEIGE","#D6C9A8","浅卡其色","浅卡其");
    }
    public record Palette(String version,Map<String,Shade> shades,Map<String,String> aliases) {
        public Palette { shades=Collections.unmodifiableMap(new LinkedHashMap<>(shades));aliases=Collections.unmodifiableMap(new LinkedHashMap<>(aliases)); }
    }
    private static volatile Palette current=new Palette(VERSION,SHADES,ALIASES);
    public static String version(){return current.version();}
    public static Map<String,String> aliases(){return current.aliases();}
    public static Palette snapshot(){return current;}
    public static synchronized void install(Palette palette){validate(palette);current=palette;}
    public static void validate(Palette palette){
        if(palette==null||palette.shades().isEmpty()||palette.shades().size()>500||palette.aliases().size()>5000)throw new IllegalArgumentException("Invalid palette size");
        for(var e:palette.shades().entrySet())if(!e.getKey().matches("[A-Z][A-Z0-9_]{0,63}")||!e.getValue().hex().matches("#[0-9A-Fa-f]{6}")
                ||!palette.shades().containsKey(e.getValue().family())||e.getValue().label().isBlank())throw new IllegalArgumentException("Invalid palette definition");
        for(var e:palette.aliases().entrySet())if(e.getKey().isBlank()||e.getKey().length()>100||!palette.shades().containsKey(e.getValue()))throw new IllegalArgumentException("Invalid palette alias");
    }
    private FashionColorTaxonomy() { }
    private static void add(String code,String family,String hex,String label,String... aliases){SHADES.put(code,new Shade(family,hex,label));ALIASES.put(code,code);ALIASES.put(label,code);for(String a:aliases)ALIASES.put(a,code);}
    public static String code(String value){String v=value==null?"":value.strip().replace('-','_').replace(' ','_').toUpperCase(Locale.ROOT);
        if(v.startsWith("EXACT_"))return "EXACT:"+code(v.substring(6));
        if(v.startsWith("EXACT:"))return "EXACT:"+code(v.substring(6));return current.aliases().getOrDefault(v,v);}
    public static boolean recognized(String code){return current.shades().containsKey(code(code).replace("EXACT:",""));}
    public static String family(String value){Shade s=current.shades().get(code(value).replace("EXACT:",""));return s==null?"":s.family();}
    public static String hex(String value){Shade s=current.shades().get(code(value).replace("EXACT:",""));return s==null?"":s.hex();}
    public static String label(String value){Shade s=current.shades().get(code(value).replace("EXACT:",""));return s==null?value:s.label();}
    public static Set<String> variants(String value){String c=code(value);if(c.startsWith("EXACT:"))return aliasesFor(Set.of(c.substring(6)));
        Shade shade=current.shades().get(c);if(shade==null)return c.isBlank()?Set.of():Set.of(c);
        // Basic family names expand; named shades remain exact after canonical alias normalization.
        if(!c.equals(shade.family()))return aliasesFor(Set.of(c));
        var result=new LinkedHashSet<String>();current.shades().forEach((k,s)->{if(s.family().equals(c))result.add(k);});return aliasesFor(result);}
    private static Set<String> aliasesFor(Set<String> codes){var result=new LinkedHashSet<>(codes);current.aliases().forEach((a,c)->{if(a.matches("[A-Z_]+")&&codes.contains(c))result.add(a);});return Set.copyOf(result);}
    public static boolean matches(String expected,String actual){return variants(expected).contains(code(actual));}
    public static boolean comparableFamily(String target,String actual){String a=family(target),b=family(actual);
        return !a.isBlank()&&(a.equals(b)||Set.of(a,b).equals(Set.of("BLUE","CYAN"))||Set.of(a,b).equals(Set.of("GREEN","CYAN")));}
    public static Map<String,Shade> shades(){return current.shades();}
}
