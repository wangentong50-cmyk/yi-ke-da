package com.example.ykdsummer.fashion.domain;

import java.util.*;

/** One vocabulary for model contracts, tool arguments and executable visual conditions.
 * Only normalizes already structured values; never parses or rewrites a customer sentence. */
public final class FashionAttributeCatalog {
    public static final String VERSION = "fashion-attributes-20261023-v1";
    private FashionAttributeCatalog() { }
    private static Set<String> values(String text) { return Set.of(text.split(" ")); }
    public static final Set<String> CATEGORIES = values("ALL TOP BOTTOM PANTS OUTERWEAR ONE_PIECE SHIRT BLOUSE T_SHIRT POLO POLO_FAMILY KNITWEAR KNIT_TOP SWEATER CARDIGAN HOODIE SWEATSHIRT SWEATSHIRT_FAMILY VEST TANK_TOP CAMISOLE OVERSHIRT LONG_SLEEVE_TOP OTHER_TOP JEANS TROUSERS STRAIGHT_PANTS CASUAL_PANTS CARGO_PANTS SWEATPANTS LEGGINGS SHORTS DENIM_SHORTS SKIRT JACKET DENIM_JACKET LEATHER_JACKET BLAZER COAT TRENCH_COAT DOWN_JACKET PUFFER_JACKET WINDBREAKER DRESS JUMPSUIT ROMPER SHOES SNEAKERS LOAFERS BOOTS SANDALS BAG ACCESSORY HAT BELT");
    private static final Map<String,Set<String>> VOCABULARY = Map.ofEntries(
        Map.entry("FIT",values("REGULAR SLIM RELAXED OVERSIZED LOOSE FITTED SKINNY")),
        Map.entry("STYLE",values("MINIMAL CASUAL COMMUTER WORKWEAR STREET SPORTY SPORT ATHLEISURE OUTDOOR PREPPY VINTAGE RETRO FORMAL BUSINESS ELEGANT ROMANTIC CLASSIC")),
        Map.entry("PATTERN",values("SOLID STRIPED CHECKED PRINT GRAPHIC LETTER COLOR_BLOCK CAMOUFLAGE TEXTURED FLORAL POLKA_DOT ANIMAL LEOPARD HOUNDSTOOTH")),
        Map.entry("LENGTH",values("REGULAR LONG LONG_LENGTH FULL_LENGTH SHORT SHORT_LENGTH SHORTS_LENGTH CROPPED ANKLE_LENGTH KNEE_LENGTH MIDI MAXI MINI")),
        Map.entry("SLEEVE",values("LONG_SLEEVE SHORT_SLEEVE SLEEVELESS THREE_QUARTER_SLEEVE HALF_SLEEVE CAP_SLEEVE")),
        Map.entry("LEG_SHAPE",values("STRAIGHT WIDE_LEG TAPERED FLARE BOOTCUT SKINNY JOGGER")),
        Map.entry("SILHOUETTE",values("STRAIGHT WIDE_LEG TAPERED FLARE H_LINE A_LINE O_LINE X_LINE FITTED STRUCTURED OVERSIZED RELAXED")),
        Map.entry("COLLAR",values("CREW_NECK V_NECK HOODED MOCK_NECK TURTLENECK POLO_COLLAR SHIRT_COLLAR STAND_COLLAR OTHER_COLLAR LAPEL NOTCHED_LAPEL")),
        Map.entry("CLOSURE",values("BUTTON ZIPPER PULLOVER SNAP OPEN_FRONT TIE HOOK")),
        Map.entry("THICKNESS",values("LIGHT MEDIUM HEAVY THIN THICK")),
        Map.entry("OCCASION",values("DAILY COMMUTE EVENT TRAVEL SPORT SCHOOL INTERVIEW DATE OUTDOOR FORMAL")),
        Map.entry("SEASON",values("SPRING SUMMER AUTUMN WINTER SPRING_AUTUMN ALL_SEASON")),
        Map.entry("FABRIC_APPEARANCE",FashionVisualFeatures.APPEARANCE),
        Map.entry("COLOR_TONE",values("DARK LIGHT")),
        Map.entry("PALETTE",values("DARK LIGHT LIVELY")));

    public static Set<String> allowed(String dimension) {
        if ("CATEGORY".equals(dimension)) return CATEGORIES;
        if ("COLOR".equals(dimension)) {
            var colors=new TreeSet<>(FashionColorTaxonomy.shades().keySet());
            for(String c:List.copyOf(colors))colors.add(FashionColorTaxonomy.family(c));
            colors.remove("");return Collections.unmodifiableSet(colors);
        }
        return VOCABULARY.getOrDefault(dimension,Set.of());
    }
    public static String normalize(String dimension,String category,String value) {
        if(value==null||value.isBlank())return "";
        String v=FashionAttributeNormalizer.token(value);
        if("COLOR".equals(dimension)) {
            String color=FashionColorTaxonomy.code(value);
            if(!FashionColorTaxonomy.recognized(color))throw invalid(dimension,value);
            return color.startsWith("EXACT:")?"EXACT_"+color.substring(6):color;
        }
        if("PATTERN".equals(dimension))v=switch(v){case "PRINTED"->"PRINT";case "PLAID"->"CHECKED";default->v;};
        if("STYLE".equals(dimension))v=switch(v){case "COMMUTE"->"COMMUTER";case "MINIMALIST"->"MINIMAL";default->v;};
        if("FIT".equals(dimension))v=switch(v){case "LOOSE"->"RELAXED";case "FITTED"->"SLIM";default->v;};
        if("CATEGORY".equals(dimension))v=switch(v){case "TOPS"->"TOP";case "BOTTOMS"->"BOTTOM";default->v;};
        if("LENGTH".equals(dimension)&&isPants(category))v=switch(v){
            case "LONG","LONG_LENGTH"->"FULL_LENGTH";case "SHORT","SHORT_LENGTH"->"SHORTS_LENGTH";default->v;};
        if("LENGTH".equals(dimension)&&isPants(category)&&!Set.of("FULL_LENGTH","SHORTS_LENGTH","CROPPED","ANKLE_LENGTH","KNEE_LENGTH").contains(v))
            throw new IllegalArgumentException("裤装长度仅支持FULL_LENGTH/SHORTS_LENGTH/CROPPED/ANKLE_LENGTH/KNEE_LENGTH，不使用REGULAR或衣长代码");
        if(!Objects.toString(category,"").isBlank()&&isPants(category)&&Set.of("SLEEVE","COLLAR").contains(dimension))
            throw new IllegalArgumentException("裤装不支持袖长或领型筛选");
        if(!allowed(dimension).contains(v))throw invalid(dimension,value);
        return v;
    }
    public static boolean isPants(String category) {
        return Set.of("BOTTOM","PANTS","JEANS","TROUSERS","STRAIGHT_PANTS","CASUAL_PANTS","CARGO_PANTS","SWEATPANTS","LEGGINGS","SHORTS","DENIM_SHORTS").contains(FashionAttributeNormalizer.token(category));
    }
    public static String garmentCategory(String parent,String subCategory){
        String sub=FashionAttributeNormalizer.token(subCategory);
        return CATEGORIES.contains(sub)?sub:parent;
    }
    public static boolean sameTarget(String a,String b) {
        if(a==null||b==null||a.isBlank()||b.isBlank())return false;
        a=FashionAttributeNormalizer.token(a);b=FashionAttributeNormalizer.token(b);
        if(PARENTS.contains(a)&&PARENTS.contains(b))return a.equals(b);
        return !Collections.disjoint(WardrobeSearchCriteria.categories(a),WardrobeSearchCriteria.categories(b));
    }
    private static final Set<String> PARENTS=Set.of("TOP","BOTTOM","OUTERWEAR","ONE_PIECE","SHOES","BAG","ACCESSORY");
    public static boolean sameCategoryFamily(String a,String b) {
        return !Collections.disjoint(categoryParents(a),categoryParents(b));
    }
    private static Set<String> categoryParents(String value) {
        String code=FashionAttributeNormalizer.token(value);
        if(PARENTS.contains(code))return Set.of(code);
        if("ALL".equals(code))return PARENTS;
        if(code.isBlank())return Set.of();
        var result=new HashSet<String>();var members=WardrobeSearchCriteria.categories(code);
        for(String parent:PARENTS)if(!Collections.disjoint(members,WardrobeSearchCriteria.categories(parent)))result.add(parent);
        return result;
    }
    /** Broad categories use the stored parent; groups/fine categories use the shared catalog expansion. */
    public static boolean categoryMatches(String expected,String parent,String subCategory) {
        String code=FashionAttributeNormalizer.token(expected);
        if(code.isBlank()||"ALL".equals(code))return true;
        if(PARENTS.contains(code))return code.equals(FashionAttributeNormalizer.token(parent));
        var members=WardrobeSearchCriteria.categories(code);
        return members.contains(FashionAttributeNormalizer.token(subCategory))
            ||members.contains(FashionAttributeNormalizer.token(parent));
    }
    public static String observed(String dimension,String category,String value) {
        try{return normalize(dimension,category,value);}catch(IllegalArgumentException unknown){return "";}
    }
    public static boolean matches(String dimension,String category,String expected,String actual) {
        try{String a=observed(dimension,category,actual),e=normalize(dimension,category,expected);return !a.isBlank()&&a.equals(e);}
        catch(IllegalArgumentException invalid){return false;}
    }
    public static Map<String,String> shape(String category,Map<String,String> source) {
        var result=new LinkedHashMap<String,String>();
        if(source!=null)for(var e:source.entrySet()) {
            if(!FashionVisualFeatures.SHAPE_DIMENSIONS.contains(e.getKey()))throw invalid("shape",e.getKey());
            String value=normalize(e.getKey(),category,e.getValue());
            if(!value.isBlank())result.put(e.getKey(),value);
        }
        return Map.copyOf(result);
    }
    public static Map<String,Object> manifest() {
        var fields=new TreeMap<String,Object>();VOCABULARY.forEach((k,v)->fields.put(k,v.stream().sorted().toList()));
        fields.put("CATEGORY",CATEGORIES.stream().sorted().toList());fields.put("COLOR",allowed("COLOR").stream().sorted().toList());
        return Map.of("version",VERSION,"fields",fields,"pantsLength",Map.of("全长裤","FULL_LENGTH","短裤","SHORTS_LENGTH","截短裤","CROPPED"),
            "aliases",Map.of("裤装LONG/LONG_LENGTH","FULL_LENGTH","裤装SHORT/SHORT_LENGTH","SHORTS_LENGTH","PLAID","CHECKED","PRINTED","PRINT","STYLE.COMMUTE","COMMUTER"));
    }
    public static String instructions() {
        return "\n[统一属性合同 "+VERSION+"]\n"+manifest()+"\n只选择这里支持的标准值；裤装长裤用FULL_LENGTH，短裤用SHORTS_LENGTH，不能把长裤降成短裤。上衣衣长和袖长分开。未提出的要求留空，不编造值；用户原话与审美描述放intent/query，不当属性编码。\n自然语言可以对应标准代码，无需顾客说出英文：仅导购Query具有palette字段时，鲜亮/明快/多巴胺配色可对应palette=LIVELY；完整工具计划没有palette字段，不可编造PALETTE谓词或STYLE=LIVELY，审美描述放constraints.soft，浅色LIGHT、深色DARK；通勤COMMUTE、约会DATE、外出游玩TRAVEL按完整语义对应。LIVELY表示目录明快色组，不表示测得饱和度。\n";
    }
    private static IllegalArgumentException invalid(String dimension,String value) {
        return new IllegalArgumentException("Unsupported "+dimension+" value '"+value+"'; allowed="+new TreeSet<>(allowed(dimension)));
    }
}
