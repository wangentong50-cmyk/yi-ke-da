package com.example.ykdsummer.fashion.domain;

import static com.example.ykdsummer.fashion.domain.FashionQueryPredicate.Attribute;
import static com.example.ykdsummer.fashion.domain.FashionQueryPredicate.Polarity;
import static com.example.ykdsummer.fashion.domain.FashionQueryPredicate.Strength;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Centralized Chinese fashion lexicon with scoped negation and overlap handling. */
public final class FashionQueryPredicateParser {
    private static final List<Term> TERMS = List.of(
            term(Attribute.COLOR,"BRIGHT_RED",Strength.HARD,"大红色","大红","鲜红色","鲜红"),
            term(Attribute.COLOR,"DARK_RED",Strength.HARD,"深红色","深红","暗红色","暗红"),
            term(Attribute.COLOR,"BURGUNDY",Strength.HARD,"酒红色","酒红"),
            term(Attribute.COLOR,"CHERRY_BLOSSOM_PINK",Strength.HARD,"樱花粉色","樱花粉"),
            term(Attribute.COLOR,"DIAMOND_PINK",Strength.HARD,"钻石粉色","钻石粉"),
            term(Attribute.COLOR,"DARK_PINK",Strength.HARD,"深粉色","深粉"),
            term(Attribute.COLOR,"LIGHT_PINK",Strength.HARD,"浅粉色","浅粉"),
            term(Attribute.COLOR,"PINK",Strength.HARD,"粉红色","粉红","粉色"),
            term(Attribute.COLOR,"CYAN",Strength.HARD,"青色"),
            term(Attribute.SLEEVE, "LONG_SLEEVE", Strength.HARD, "长袖"),
            term(Attribute.SLEEVE, "SHORT_SLEEVE", Strength.HARD, "短袖"),
            term(Attribute.SLEEVE, "SLEEVELESS", Strength.HARD, "无袖"),
            term(Attribute.COLLAR, "HOODED", Strength.HARD, "连帽", "帽衫"),
            term(Attribute.COLLAR, "CREW_NECK", Strength.HARD, "圆领"),
            term(Attribute.COLLAR, "SHIRT_COLLAR", Strength.HARD, "衬衫领", "翻领"),
            term(Attribute.COLLAR, "POLO_COLLAR", Strength.HARD, "polo领"),
            term(Attribute.COLLAR, "STAND_COLLAR", Strength.HARD, "立领"),
            term(Attribute.COLLAR, "MOCK_NECK", Strength.HARD, "半高领"),
            fixed(Attribute.COLLAR, "HOODED", Polarity.EXCLUDE, Strength.HARD, "无帽"),
            term(Attribute.CLOSURE, "ZIPPER", Strength.HARD, "拉链"),
            term(Attribute.CLOSURE, "BUTTON", Strength.HARD, "纽扣", "扣子", "排扣"),
            term(Attribute.CLOSURE, "PULLOVER", Strength.HARD, "套头"),
            fixed(Attribute.FIT, "RELAXED", Polarity.EXCLUDE, Strength.HARD,
                    "不要宽松", "不想要宽松", "不需要宽松", "排除宽松", "非宽松", "不是宽松"),
            fixed(Attribute.FIT, "OVERSIZED", Polarity.EXCLUDE, Strength.HARD,
                    "不要超宽松", "不想要超宽松", "排除超宽松"),
            term(Attribute.LEG_SHAPE, "WIDE_LEG", Strength.HARD, "阔腿", "宽腿"),
            term(Attribute.LEG_SHAPE, "STRAIGHT", Strength.HARD, "直筒"),
            term(Attribute.LEG_SHAPE, "JOGGER", Strength.HARD, "束脚", "收口裤"),
            term(Attribute.LEG_SHAPE, "TAPERED", Strength.HARD, "窄脚", "小脚", "锥形"),
            term(Attribute.PATTERN, "CAMOUFLAGE", Strength.HARD, "迷彩"),
            term(Attribute.PATTERN, "CHECKED", Strength.HARD, "棋盘格", "格纹", "格子"),
            term(Attribute.PATTERN, "STRIPED", Strength.HARD, "条纹"),
            term(Attribute.PATTERN, "PRINT", Strength.HARD, "印花", "图案"),
            term(Attribute.PATTERN, "SOLID", Strength.HARD, "无图案", "纯色"),
            term(Attribute.LENGTH, "EXTRA_LONG", Strength.HARD, "超长款"),
            term(Attribute.LENGTH, "LONG", Strength.HARD, "长款"),
            term(Attribute.LENGTH, "CROPPED", Strength.HARD, "短款"),
            term(Attribute.LENGTH, "CROPPED_PANTS", Strength.HARD, "九分裤", "七分裤"),
            term(Attribute.LENGTH, "SHORTS_LENGTH", Strength.HARD, "五分裤"),
            term(Attribute.THICKNESS, "LIGHT", Strength.SOFT, "轻薄", "薄款", "薄外套", "薄上衣", "薄长裤", "薄裤", "薄下装"),
            term(Attribute.THICKNESS, "HEAVY", Strength.SOFT, "厚款", "厚实"),
            term(Attribute.BREATHABILITY, "HIGH", Strength.SOFT, "高透气", "透气"),
            // Compound color phrases are hard AND constraints. A single white
            // or blue item must not satisfy a request for a blue-white garment.
            term(Attribute.COLOR, "GRAY_WHITE", Strength.HARD, "灰白色", "灰白"),
            term(Attribute.COLOR, "BLACK_GRAY", Strength.HARD, "黑灰色", "黑灰"),
            term(Attribute.COLOR, "BLACK_WHITE", Strength.HARD, "黑白色", "黑白"),
            term(Attribute.COLOR, "BLUE_WHITE", Strength.HARD, "蓝白色", "蓝白"),
            term(Attribute.COLOR, "OFF_WHITE", Strength.SOFT_FAMILY, "象牙白", "米白色", "米白"),
            term(Attribute.COLOR, "LIGHT_KHAKI", Strength.SOFT_FAMILY, "浅卡其色", "浅卡其"),
            term(Attribute.COLOR, "BLUE_GRAY", Strength.HARD, "蓝灰色", "蓝灰"),
            term(Attribute.COLOR, "DENIM_BLUE", Strength.HARD, "牛仔蓝色", "牛仔蓝"),
            term(Attribute.COLOR, "NAVY", Strength.HARD, "藏青色", "藏青", "深蓝色", "深蓝"),
            term(Attribute.COLOR, "LIGHT_GRAY", Strength.HARD, "浅灰色", "浅灰"),
            term(Attribute.COLOR, "DARK_GRAY", Strength.HARD, "深灰色", "深灰"),
            term(Attribute.COLOR, "CHARCOAL", Strength.HARD, "炭灰色", "炭灰"),
            term(Attribute.COLOR, "DARK_BROWN", Strength.HARD, "深棕色", "深棕"),
            term(Attribute.COLOR, "BROWN", Strength.HARD, "棕灰色", "棕灰", "灰棕色", "灰棕",
                    "咖啡色", "咖色", "棕色"),
            term(Attribute.COLOR, "BEIGE", Strength.HARD, "米灰色", "米灰", "米色"),
            term(Attribute.COLOR, "LIGHT_BLUE", Strength.HARD, "浅蓝色", "浅蓝"),
            term(Attribute.COLOR, "KHAKI", Strength.HARD, "卡其色", "卡其"),
            term(Attribute.COLOR, "CAMEL", Strength.HARD, "驼色"),
            term(Attribute.COLOR, "PURPLE", Strength.HARD, "浅紫色", "浅紫", "薰衣草色", "紫色", "紫"),
            term(Attribute.COLOR, "DARK", Strength.HARD, "深色"),
            term(Attribute.COLOR, "LIGHT", Strength.HARD, "浅色"),
            term(Attribute.COLOR, "BLACK", Strength.HARD, "黑色", "黑"),
            term(Attribute.COLOR, "WHITE", Strength.HARD, "白色", "白"),
            term(Attribute.COLOR, "GRAY", Strength.HARD, "灰色", "灰"),
            term(Attribute.COLOR, "BLUE", Strength.HARD, "蓝色", "蓝"),
            term(Attribute.COLOR, "RED", Strength.HARD, "红色", "红"),
            term(Attribute.COLOR, "GREEN", Strength.HARD, "绿色", "绿"),
            term(Attribute.STYLE, "ATHLEISURE", Strength.SOFT,
                    "运动休闲", "运动风", "运动款", "运动感", "运动短裤", "运动长裤", "运动上衣", "运动外套")
    );

    private FashionQueryPredicateParser() { }

    public static ParseResult parse(String query) {
        String normalized = query == null ? "" : query.toLowerCase(Locale.ROOT);
        List<Hit> candidates = new ArrayList<>();
        for (Term term : TERMS) {
            // Color semantics are supplied by the validated plan, never re-inferred from a tool keyword.
            if(term.attribute()==Attribute.COLOR)continue;
            for (String phrase : term.phrases()) {
                int start = 0;
                while (start < normalized.length()) {
                    int index = normalized.indexOf(phrase.toLowerCase(Locale.ROOT), start);
                    if (index < 0) break;
                    candidates.add(new Hit(term, phrase, index, index + phrase.length()));
                    start = index + Math.max(1, phrase.length());
                }
            }
        }
        candidates.sort(Comparator.comparingInt(Hit::length).reversed().thenComparingInt(Hit::start));
        Map<Attribute, List<int[]>> occupied = new EnumMap<>(Attribute.class);
        List<Hit> accepted = new ArrayList<>();
        for (Hit hit : candidates) {
            List<int[]> ranges = occupied.computeIfAbsent(hit.term().attribute(), ignored -> new ArrayList<>());
            boolean overlaps = ranges.stream().anyMatch(range -> hit.start() < range[1] && hit.end() > range[0]);
            if (!overlaps) {
                ranges.add(new int[]{hit.start(), hit.end()});
                accepted.add(hit);
            }
        }
        accepted.sort(Comparator.comparingInt(Hit::start));
        Map<String, FashionQueryPredicate> unique = new LinkedHashMap<>();
        for (Hit hit : accepted) {
            Polarity polarity = hit.term().fixedPolarity() != null ? hit.term().fixedPolarity()
                    : negated(normalized, hit.start()) ? Polarity.EXCLUDE : Polarity.INCLUDE;
            FashionQueryPredicate predicate = new FashionQueryPredicate(hit.term().attribute(), polarity,
                    hit.term().value(), hit.term().strength(), hit.phrase());
            unique.putIfAbsent(predicate.attribute() + "|" + predicate.polarity() + "|" + predicate.value(), predicate);
        }
        List<FashionQueryPredicate> predicates = List.copyOf(unique.values());
        return new ParseResult(predicates, conflicts(predicates));
    }

    public static List<FashionQueryConflict> conflicts(List<FashionQueryPredicate> predicates) {
        if (predicates == null || predicates.isEmpty()) return List.of();
        Map<Attribute, List<FashionQueryPredicate>> grouped = new EnumMap<>(Attribute.class);
        predicates.stream().filter(value -> value.strength() == Strength.HARD)
                .forEach(value -> grouped.computeIfAbsent(value.attribute(), ignored -> new ArrayList<>()).add(value));
        List<FashionQueryConflict> conflicts = new ArrayList<>();
        grouped.forEach((attribute, values) -> {
            Set<String> includes = values.stream().filter(value -> value.polarity() == Polarity.INCLUDE)
                    .map(FashionQueryPredicate::value).collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
            Set<String> excludes = values.stream().filter(value -> value.polarity() == Polarity.EXCLUDE)
                    .map(FashionQueryPredicate::value).collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
            Set<String> same = new LinkedHashSet<>(includes);
            same.retainAll(excludes);
            if (!same.isEmpty() || includes.size() > 1) {
                String reason = !same.isEmpty() ? "SAME_VALUE_INCLUDED_AND_EXCLUDED" : "MULTIPLE_HARD_INCLUDES";
                conflicts.add(new FashionQueryConflict(attribute,
                        values.stream().map(FashionQueryPredicate::value).distinct().toList(),
                        values.stream().map(FashionQueryPredicate::evidence).filter(value -> !value.isBlank()).toList(),
                        reason));
            }
        });
        return List.copyOf(conflicts);
    }

    private static boolean negated(String value, int index) {
        int segmentStart = 0;
        for (int cursor = index - 1; cursor >= 0; cursor--) {
            if ("，,。；;！!?、".indexOf(value.charAt(cursor)) >= 0) {
                segmentStart = cursor + 1;
                break;
            }
        }
        String prefix = value.substring(segmentStart, index).replaceAll("\\s+", "");
        return List.of("不要", "不想要", "不需要", "无需", "排除", "去掉", "别要", "不是", "别",
                        "不要穿", "不穿", "别穿")
                .stream().anyMatch(prefix::endsWith);
    }

    private static Term term(Attribute attribute, String value, Strength strength, String... phrases) {
        return new Term(attribute, value, null, strength, List.of(phrases));
    }
    private static Term fixed(Attribute attribute, String value, Polarity polarity, Strength strength,
            String... phrases) {
        return new Term(attribute, value, polarity, strength, List.of(phrases));
    }

    private record Term(Attribute attribute, String value, Polarity fixedPolarity,
            Strength strength, List<String> phrases) { }
    private record Hit(Term term, String phrase, int start, int end) {
        int length() { return end - start; }
    }
    public record ParseResult(List<FashionQueryPredicate> predicates, List<FashionQueryConflict> conflicts) {
        public ParseResult {
            predicates = predicates == null ? List.of() : List.copyOf(predicates);
            conflicts = conflicts == null ? List.of() : List.copyOf(conflicts);
        }
    }
}
