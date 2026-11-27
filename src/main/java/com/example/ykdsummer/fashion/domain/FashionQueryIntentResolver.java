package com.example.ykdsummer.fashion.domain;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Converts reliable Chinese clothing phrases into structured search constraints.
 *
 * <p>The model may still provide only TOP/BOTTOM and put the detail in keyword.
 * This resolver makes that legal input path deterministic before vector search,
 * so a semantic hit cannot silently widen an exact request during fallback.</p>
 */
public final class FashionQueryIntentResolver {

    private FashionQueryIntentResolver() { }

    public static FashionResolvedSearch resolve(FashionProductSearch request) {
        return resolve(request, FashionSearchScope.AMBIGUOUS);
    }

    public static FashionResolvedSearch resolve(FashionProductSearch request, FashionSearchScope sourceScope) {
        FashionProductSearch safe = request == null
                ? new FashionProductSearch(null, null, null, null, null, null, null, null, 6) : request;
        String keyword = safe.keyword() == null ? "" : safe.keyword().strip();
        FashionQueryPredicateParser.ParseResult parsed = FashionQueryPredicateParser.parse(keyword);
        String explicitCategory = FashionAttributeNormalizer.token(safe.categoryCode());
        String category = categoryFrom(keyword, explicitCategory);
        String color = hasValue(safe.color()) ? safe.color() : "";
        String explicitFit = FashionAttributeNormalizer.token(safe.fitCode());
        String fit = hasValue(safe.fitCode()) && !Set.of("STRAIGHT", "WIDE_LEG", "TAPERED").contains(explicitFit)
                ? safe.fitCode() : fitFrom(keyword);
        if (excludedByParsedFitPredicate(fit, parsed.predicates())) fit = "";
        String silhouette = "";
        String parsedPattern = included(parsed.predicates(), FashionQueryPredicate.Attribute.PATTERN,
                FashionQueryPredicate.Strength.HARD);
        String pattern = !parsedPattern.isBlank() ? parsedPattern : patternFrom(keyword);
        String material = materialFrom(keyword);
        String parsedLength = included(parsed.predicates(), FashionQueryPredicate.Attribute.LENGTH,
                FashionQueryPredicate.Strength.HARD);
        String length = !parsedLength.isBlank() ? parsedLength : lengthFrom(keyword);
        boolean bottomRequest = isBottomCategory(category) || containsPositive(keyword, "裤", "下装");
        if (bottomRequest && "LONG".equals(length)) {
            // “长款裤子/长款长裤” expresses the bottom family itself. The
            // LONG code describes garment length for tops/outerwear and would
            // incorrectly reject normal FULL_LENGTH pants.
            length = "";
            parsedLength = "";
        }
        FashionSearchExclusions detectedExclusions = exclusionsFrom(keyword);
        FashionSearchExclusions exclusions = safe.exclusions().merge(detectedExclusions);
        Set<String> categories = categoryCodes(category);

        Set<String> styleTags = new LinkedHashSet<>();
        if (safe.styleTag() != null && !safe.styleTag().isBlank()) styleTags.add(safe.styleTag());
        styleTags.addAll(styleTagsFrom(keyword));
        List<FashionQueryPredicate> parsedPredicates = parsed.predicates().stream()
                .filter(value -> !(bottomRequest && value.attribute() == FashionQueryPredicate.Attribute.LENGTH
                        && "LONG".equals(value.value())))
                .toList();
        List<FashionQueryPredicate> predicates = predicates(safe, keyword, category, color, styleTags,
                fit, pattern, silhouette, length, material, exclusions, parsedPredicates, explicitFit);
        WardrobeSearchCriteria criteria = new WardrobeSearchCriteria(
                categories,
                color,
                styleTags,
                fit,
                pattern,
                safe.seasonTag() == null ? Set.of() : Set.of(safe.seasonTag()),
                safe.occasionTag() == null ? Set.of() : Set.of(safe.occasionTag()),
                silhouette,
                length,
                material,
                exclusions.categoryCodes(),
                exclusions.colors(),
                exclusions.materials(),
                predicates);
        boolean broadCategory = isBroad(category, keyword, explicitCategory);
        boolean primaryColorOnly = !criteria.color().isBlank();
        return new FashionResolvedSearch(criteria, broadCategory, primaryColorOnly,
                sourceScope, hardConstraints(criteria, sourceScope), relaxableConstraints(criteria),
                FashionQueryPredicateParser.conflicts(predicates));
    }

    private static Set<String> hardConstraints(WardrobeSearchCriteria criteria, FashionSearchScope sourceScope) {
        Set<String> result = new LinkedHashSet<>();
        if (sourceScope != null && sourceScope != FashionSearchScope.AMBIGUOUS) result.add("SOURCE_SCOPE");
        if (!criteria.categoryCodes().isEmpty()) result.add("CATEGORY");
        if (!criteria.color().isBlank()) result.add("COLOR");
        if (!criteria.patternCode().isBlank()) result.add("PATTERN");
        if (!criteria.lengthCode().isBlank()) result.add("LENGTH");
        if (!criteria.material().isBlank()) result.add("MATERIAL");
        if (!criteria.excludedCategoryCodes().isEmpty()
                || !criteria.excludedColors().isEmpty()
                || !criteria.excludedMaterials().isEmpty()
                || criteria.predicates().stream().anyMatch(value ->
                value.polarity() == FashionQueryPredicate.Polarity.EXCLUDE)) result.add("EXCLUSION");
        criteria.predicates().stream()
                .filter(value -> value.strength() == FashionQueryPredicate.Strength.HARD)
                .forEach(value -> result.add(value.attribute().name()));
        return result;
    }

    private static Set<String> relaxableConstraints(WardrobeSearchCriteria criteria) {
        Set<String> result = new LinkedHashSet<>();
        if (!criteria.color().isBlank()) result.add("COLOR_TONE");
        if (!criteria.fitCode().isBlank() || !criteria.silhouetteCode().isBlank()) result.add("FIT");
        if (!criteria.styleTags().isEmpty()) result.add("STYLE");
        if (!criteria.seasonTags().isEmpty()) result.add("SEASON");
        if (!criteria.occasionTags().isEmpty()) result.add("OCCASION");
        return result;
    }

    /**
     * Builds a second, explicitly approved lane.  Only color tone and fit/
     * silhouette can be removed here; all category, material, length, pattern,
     * source and negative constraints remain intact.
     */
    public static WardrobeSearchCriteria relaxedCriteria(
            WardrobeSearchCriteria criteria, Set<String> allowedRelaxations) {
        if (criteria == null) return WardrobeSearchCriteria.from(null, null, List.of(), null, null, List.of(), List.of(), null);
        Set<String> approved = FashionSearchRelaxations.normalize(allowedRelaxations);
        String color = approved.contains(FashionSearchRelaxations.COLOR_TONE) ? "" : criteria.color();
        String fit = approved.contains(FashionSearchRelaxations.FIT) ? "" : criteria.fitCode();
        String silhouette = approved.contains(FashionSearchRelaxations.FIT) ? "" : criteria.silhouetteCode();
        return new WardrobeSearchCriteria(
                criteria.categoryCodes(), color, criteria.styleTags(), fit, criteria.patternCode(),
                criteria.seasonTags(), criteria.occasionTags(), silhouette, criteria.lengthCode(),
                criteria.material(), criteria.excludedCategoryCodes(), criteria.excludedColors(),
                criteria.excludedMaterials(), relaxedPredicates(criteria.predicates(), approved));
    }

    private static String categoryFrom(String keyword, String explicitCategory) {
        String raw = keyword.toLowerCase(Locale.ROOT);
        if (containsPositive(raw, "牛仔短裤", "丹宁短裤")) return "DENIM_SHORTS";
        if (containsPositive(raw, "牛仔裤", "丹宁裤", "牛仔长裤", "丹宁长裤", "牛仔九分裤", "丹宁九分裤", "牛仔七分裤", "丹宁七分裤")) return "JEANS";
        if (containsPositive(raw, "工装短裤")) return "SHORTS";
        if (containsPositive(raw, "五分裤")) return "SHORTS";
        if (containsPositive(raw, "短裤")) return "SHORTS";
        if (containsPositive(raw, "七分裤", "九分裤", "七分长裤", "九分长裤")) return "PANTS";
        if (containsPositive(raw, "直筒裤")) return "PANTS";
        if (containsPositive(raw, "窄脚裤", "小脚裤", "锥形裤")) return "PANTS";
        if (containsPositive(raw, "工装长裤")) return "CARGO_PANTS";
        if (containsPositive(raw, "休闲长裤")) return "CASUAL_PANTS";
        if (containsPositive(raw, "工装裤")) return "CARGO_PANTS";
        if (containsPositive(raw, "休闲裤")) return "CASUAL_PANTS";
        if (containsPositive(raw, "西裤")) return "TROUSERS";
        if (containsPositive(raw, "运动裤", "卫裤")) return "SWEATPANTS";
        if (containsPositive(raw, "长裤", "宽松裤", "阔腿裤", "宽腿裤")) return "PANTS";
        // “裤子” is the default long-pants family. Shorts require an explicit
        // “短裤” phrase and are handled above.
        if (containsPositive(raw, "裤子")) return "PANTS";
        if (containsPositive(raw, "连帽卫衣", "连帽上衣")) return "HOODIE";
        if (containsPositive(raw, "无帽") && containsPositive(raw, "卫衣")) return "SWEATSHIRT";
        if (containsPositive(raw, "无帽卫衣", "圆领卫衣")) return "SWEATSHIRT";
        if (containsPositive(raw, "卫衣")) return "SWEATSHIRT_FAMILY";
        if (containsPositive(raw, "针织背心", "背心", "马甲")) return "VEST";
        if (containsPositive(raw, "针织polo", "polo衫", "polo")) return "POLO_FAMILY";
        if (containsPositive(raw, "针织开衫", "开衫")) return "CARDIGAN";
        if (containsPositive(raw, "针织上衣", "针织衫", "毛衣")) return "KNIT_TOP";
        if (containsPositive(raw, "衬衫", "衬衣")) return "SHIRT";
        if (containsPositive(raw, "t恤", "t-shirt", "tee", "短袖")) return "T_SHIRT";
        if (containsPositive(raw, "针织衫", "毛衣")) return "KNITWEAR";
        if (containsPositive(raw, "防风夹克", "防风外套")) return "WINDBREAKER";
        if (containsPositive(raw, "风衣")) return "TRENCH_COAT";
        if (containsPositive(raw, "牛仔夹克", "丹宁夹克", "牛仔外套", "丹宁外套")) return "DENIM_JACKET";
        if (containsPositive(raw, "夹克")) return "JACKET";
        return explicitCategory;
    }

    private static boolean isBottomCategory(String category) {
        return Set.of("BOTTOM", "PANTS", "JEANS", "SHORTS", "DENIM_SHORTS", "CARGO_PANTS",
                "CASUAL_PANTS", "TROUSERS", "SWEATPANTS", "SKIRT").contains(category);
    }

    private static Set<String> categoryCodes(String category) {
        if ("POLO_FAMILY".equals(category)) return Set.of("POLO", "POLO_SHIRT");
        if ("SWEATSHIRT_FAMILY".equals(category)) return Set.of("HOODIE", "SWEATSHIRT");
        if ("JACKET".equals(category)) return Set.of("JACKET", "DENIM_JACKET");
        if (category == null || category.isBlank()) return Set.of();
        return WardrobeSearchCriteria.from(category, null, List.of(), null, null, List.of(), List.of(), null)
                .categoryCodes();
    }

    private static boolean isBroad(String category, String keyword, String explicitCategory) {
        if ("TOP".equals(category) || "BOTTOM".equals(category) || "OUTERWEAR".equals(category)) return true;
        if ("POLO_FAMILY".equals(category)) return false;
        if ("PANTS".equals(category) && keyword.contains("裤子")) return true;
        if (!hasValue(category)) return true;
        if (hasValue(explicitCategory) && !Set.of("TOP", "BOTTOM", "OUTERWEAR").contains(explicitCategory)) {
            return false;
        }
        return keyword.isBlank();
    }


    private static String fitFrom(String keyword) {
        if (containsPositive(keyword, "超宽松", "oversize", "oversized")) return "OVERSIZED";
        if (containsPositive(keyword, "宽松")) return "RELAXED";
        if (containsPositive(keyword, "修身", "紧身")) return "SLIM";
        if (containsPositive(keyword, "合身", "常规")) return "REGULAR";
        return null;
    }

    private static boolean excludedByParsedFitPredicate(String fit, List<FashionQueryPredicate> predicates) {
        String expected = FashionAttributeNormalizer.token(fit);
        if (expected.isBlank() || predicates == null) return false;
        return predicates.stream().anyMatch(predicate ->
                predicate.attribute() == FashionQueryPredicate.Attribute.FIT
                        && predicate.polarity() == FashionQueryPredicate.Polarity.EXCLUDE
                        && (predicate.value().equals(expected)
                        || ("OVERSIZED".equals(expected) && "RELAXED".equals(predicate.value()))));
    }

    private static String silhouetteFrom(String keyword) {
        if (containsPositive(keyword, "阔腿", "宽腿")) return "WIDE_LEG";
        if (containsPositive(keyword, "直筒")) return "STRAIGHT";
        if (containsPositive(keyword, "窄脚", "小脚", "锥形")) return "TAPERED";
        return null;
    }

    private static String lengthFrom(String keyword) {
        if (containsPositive(keyword, "超长")) return "EXTRA_LONG";
        if (containsPositive(keyword, "长款")) return "LONG";
        if (containsPositive(keyword, "短款")) return "CROPPED";
        if (containsPositive(keyword, "五分裤")) return "SHORTS_LENGTH";
        if (containsPositive(keyword, "九分裤", "七分裤", "九分长裤", "七分长裤")) return "CROPPED_PANTS";
        return null;
    }

    private static String materialFrom(String keyword) {
        if (containsPositive(keyword, "针织")) return "KNIT";
        if (containsPositive(keyword, "牛仔", "丹宁")) return "DENIM";
        if (containsPositive(keyword, "棉质", "棉")) return "COTTON";
        if (containsPositive(keyword, "羊毛")) return "WOOL";
        if (containsPositive(keyword, "皮革", "皮质")) return "LEATHER";
        if (containsPositive(keyword, "亚麻")) return "LINEN";
        return null;
    }

    private static String patternFrom(String keyword) {
        if (containsPositive(keyword, "迷彩")) return "CAMOUFLAGE";
        if (containsPositive(keyword, "格纹", "格子", "棋盘格")) return "CHECKED";
        if (containsPositive(keyword, "条纹")) return "STRIPED";
        if (containsPositive(keyword, "印花", "图案")) return "PRINT";
        if (containsPositive(keyword, "纯色", "无图案")) return "SOLID";
        return null;
    }

    private static Set<String> styleTagsFrom(String keyword) {
        Set<String> result = new LinkedHashSet<>();
        if (containsPositive(keyword, "工装")) result.add("WORKWEAR");
        if (containsPositive(keyword, "机能")) result.add("WORKWEAR");
        if (containsPositive(keyword, "街头")) result.add("STREET");
        if (containsPositive(keyword, "复古")) result.add("VINTAGE");
        if (containsPositive(keyword, "通勤")) result.add("COMMUTER");
        if (containsPositive(keyword, "户外")) result.add("OUTDOOR");
        if (containsPositive(keyword, "简约")) result.add("MINIMAL");
        if (containsPositive(keyword, "薄款", "轻薄", "透气")) result.add("LIGHTWEIGHT");
        return Set.copyOf(result);
    }


    private static List<FashionQueryPredicate> predicates(FashionProductSearch safe, String keyword,
            String category, String color, Set<String> styles, String fit, String pattern, String silhouette,
            String length, String material, FashionSearchExclusions exclusions,
            List<FashionQueryPredicate> parsed, String explicitFit) {
        List<FashionQueryPredicate> values = new ArrayList<>(parsed);
        add(values, FashionQueryPredicate.Attribute.CATEGORY, FashionQueryPredicate.Polarity.INCLUDE,
                category, FashionQueryPredicate.Strength.HARD, keyword);
        add(values, FashionQueryPredicate.Attribute.COLOR, FashionQueryPredicate.Polarity.INCLUDE,
                color, FashionQueryPredicate.Strength.HARD, hasValue(safe.color()) ? safe.color() : keyword);
        styles.forEach(value -> add(values, FashionQueryPredicate.Attribute.STYLE,
                FashionQueryPredicate.Polarity.INCLUDE, value, FashionQueryPredicate.Strength.SOFT, keyword));
        add(values, FashionQueryPredicate.Attribute.FIT, FashionQueryPredicate.Polarity.INCLUDE,
                fit, FashionQueryPredicate.Strength.SOFT, keyword);
        add(values, FashionQueryPredicate.Attribute.PATTERN, FashionQueryPredicate.Polarity.INCLUDE,
                pattern, FashionQueryPredicate.Strength.HARD, keyword);
        add(values, FashionQueryPredicate.Attribute.SILHOUETTE, FashionQueryPredicate.Polarity.INCLUDE,
                silhouette, FashionQueryPredicate.Strength.SOFT, keyword);
        add(values, FashionQueryPredicate.Attribute.LENGTH, FashionQueryPredicate.Polarity.INCLUDE,
                length, FashionQueryPredicate.Strength.HARD, keyword);
        add(values, FashionQueryPredicate.Attribute.MATERIAL, FashionQueryPredicate.Polarity.INCLUDE,
                material, FashionQueryPredicate.Strength.HARD, keyword);
        if (Set.of("STRAIGHT", "WIDE_LEG", "TAPERED").contains(explicitFit)) {
            add(values, FashionQueryPredicate.Attribute.LEG_SHAPE, FashionQueryPredicate.Polarity.INCLUDE,
                    explicitFit, FashionQueryPredicate.Strength.HARD, safe.fitCode());
        }
        exclusions.categoryCodes().forEach(value -> add(values, FashionQueryPredicate.Attribute.CATEGORY,
                FashionQueryPredicate.Polarity.EXCLUDE, value, FashionQueryPredicate.Strength.HARD, keyword));
        exclusions.colors().forEach(value -> add(values, FashionQueryPredicate.Attribute.COLOR,
                FashionQueryPredicate.Polarity.EXCLUDE, value, FashionQueryPredicate.Strength.HARD, keyword));
        exclusions.materials().forEach(value -> add(values, FashionQueryPredicate.Attribute.MATERIAL,
                FashionQueryPredicate.Polarity.EXCLUDE, value, FashionQueryPredicate.Strength.HARD, keyword));
        exclusions.patterns().forEach(value -> add(values, FashionQueryPredicate.Attribute.PATTERN,
                FashionQueryPredicate.Polarity.EXCLUDE, value, FashionQueryPredicate.Strength.HARD, keyword));
        exclusions.sleeveCodes().forEach(value -> add(values, FashionQueryPredicate.Attribute.SLEEVE,
                FashionQueryPredicate.Polarity.EXCLUDE, value, FashionQueryPredicate.Strength.HARD, keyword));
        exclusions.collarCodes().forEach(value -> add(values, FashionQueryPredicate.Attribute.COLLAR,
                FashionQueryPredicate.Polarity.EXCLUDE, value, FashionQueryPredicate.Strength.HARD, keyword));
        exclusions.closureCodes().forEach(value -> add(values, FashionQueryPredicate.Attribute.CLOSURE,
                FashionQueryPredicate.Polarity.EXCLUDE, value, FashionQueryPredicate.Strength.HARD, keyword));
        exclusions.legShapeCodes().forEach(value -> add(values, FashionQueryPredicate.Attribute.LEG_SHAPE,
                FashionQueryPredicate.Polarity.EXCLUDE, value, FashionQueryPredicate.Strength.HARD, keyword));
        return values.stream().distinct().toList();
    }

    private static void add(List<FashionQueryPredicate> values, FashionQueryPredicate.Attribute attribute,
            FashionQueryPredicate.Polarity polarity, String value, FashionQueryPredicate.Strength strength,
            String evidence) {
        String normalized = FashionAttributeNormalizer.token(value);
        if (normalized.isBlank()) return;
        boolean exists = values.stream().anyMatch(current -> current.attribute() == attribute
                && current.polarity() == polarity && current.value().equals(normalized));
        if (!exists) values.add(new FashionQueryPredicate(attribute, polarity, normalized, strength, evidence));
    }

    private static String included(List<FashionQueryPredicate> predicates, FashionQueryPredicate.Attribute attribute,
            FashionQueryPredicate.Strength strength) {
        return predicates.stream().filter(value -> value.attribute() == attribute
                        && value.polarity() == FashionQueryPredicate.Polarity.INCLUDE
                        && value.strength() == strength)
                .map(FashionQueryPredicate::value).findFirst().orElse("");
    }

    private static boolean hasIncluded(List<FashionQueryPredicate> predicates,
            FashionQueryPredicate.Attribute attribute) {
        return predicates.stream().anyMatch(value -> value.attribute() == attribute
                && value.polarity() == FashionQueryPredicate.Polarity.INCLUDE);
    }

    private static List<FashionQueryPredicate> relaxedPredicates(List<FashionQueryPredicate> predicates,
            Set<String> approved) {
        return predicates.stream().filter(value -> {
            if (value.polarity() == FashionQueryPredicate.Polarity.EXCLUDE) return true;
            if (approved.contains(FashionSearchRelaxations.COLOR_TONE)
                    && value.attribute() == FashionQueryPredicate.Attribute.COLOR) return false;
            return !approved.contains(FashionSearchRelaxations.FIT)
                    || (value.attribute() != FashionQueryPredicate.Attribute.FIT
                    && value.attribute() != FashionQueryPredicate.Attribute.SILHOUETTE);
        }).toList();
    }

    /**
     * Parses negative terms on the first request as well as on refinement turns.
     * This keeps direct tool calls from relying on the vector model to interpret
     * exclusions such as “不要牛仔” or “不要 Polo”.
     */
    private static FashionSearchExclusions exclusionsFrom(String keyword) {
        Set<String> categories = new LinkedHashSet<>();
        Set<String> colors = new LinkedHashSet<>();
        Set<String> materials = new LinkedHashSet<>();

        if (containsNegated(keyword, "牛仔短裤", "丹宁短裤")) {
            categories.add("DENIM_SHORTS");
            materials.add("DENIM");
        } else if (containsNegated(keyword, "牛仔裤", "丹宁裤", "牛仔长裤", "丹宁长裤", "牛仔九分裤", "丹宁九分裤", "牛仔七分裤", "丹宁七分裤")) {
            categories.add("JEANS");
            categories.add("DENIM_SHORTS");
            materials.add("DENIM");
        } else if (containsNegated(keyword, "牛仔", "丹宁")) {
            categories.add("JEANS");
            categories.add("DENIM_SHORTS");
            materials.add("DENIM");
        }
        if (containsNegated(keyword, "短裤")) {
            categories.add("SHORTS");
            categories.add("DENIM_SHORTS");
        }
        if (containsNegated(keyword, "工装裤", "工装长裤", "工装")) categories.add("CARGO_PANTS");
        if (containsNegated(keyword, "休闲裤", "休闲长裤")) categories.add("CASUAL_PANTS");
        if (containsNegated(keyword, "西裤")) categories.add("TROUSERS");
        if (containsNegated(keyword, "运动裤", "卫裤")) categories.add("SWEATPANTS");
        if (containsExplicitLongPantsExclusion(keyword)) {
            categories.addAll(Set.of("JEANS", "STRAIGHT_PANTS", "CASUAL_PANTS", "CARGO_PANTS",
                    "TROUSERS", "SWEATPANTS", "LEGGINGS"));
        }
        if (containsNegated(keyword, "Polo", "polo", "Polo衫")) {
            categories.add("POLO");
            categories.add("POLO_SHIRT");
        }
        if (containsNegated(keyword, "夹克")) categories.add("JACKET");
        if (containsNegated(keyword, "卫衣")) {
            categories.add("HOODIE");
            categories.add("SWEATSHIRT");
        }
        if (containsNegated(keyword, "衬衫")) {
            categories.add("SHIRT");
            categories.add("BLOUSE");
        }
        if (containsNegated(keyword, "T恤", "T-shirt", "tee")) categories.add("T_SHIRT");
        if (containsNegated(keyword, "裙子", "裙")) categories.add("SKIRT");
        if (containsNegated(keyword, "背心", "马甲")) {
            categories.add("VEST");
            categories.add("TANK_TOP");
            categories.add("CAMISOLE");
        }
        if (containsNegated(keyword, "棉质", "棉")) materials.add("COTTON");
        if (containsNegated(keyword, "针织")) materials.add("KNIT");
        if (containsNegated(keyword, "羊毛")) materials.add("WOOL");
        if (containsNegated(keyword, "皮革", "皮质")) materials.add("LEATHER");
        if (containsNegated(keyword, "亚麻")) materials.add("LINEN");

        return new FashionSearchExclusions(categories, colors, materials);
    }

    private static boolean containsExplicitLongPantsExclusion(String value) {
        if (value == null || value.isBlank()) return false;
        String normalized = value.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
        return List.of("不要长裤", "不想要长裤", "不需要长裤", "无需长裤", "排除长裤",
                        "别要长裤", "不要穿长裤", "不穿长裤", "不要长裤子", "不想要长裤子")
                .stream().anyMatch(normalized::contains);
    }

    private static boolean containsPositive(String value, String... phrases) {
        for (String phrase : phrases) {
            int start = 0;
            while (start < value.length()) {
                int index = value.indexOf(phrase, start);
                if (index < 0) break;
                // Keep enough context for phrases such as “不要任何牛仔面料”;
                // a four-character window would drop the leading “不”.
                String prefix = value.substring(Math.max(0, index - 8), index);
                if (!containsNegation(prefix)) return true;
                start = index + phrase.length();
            }
        }
        return false;
    }

    private static boolean containsNegated(String value, String... phrases) {
        if (value == null || value.isBlank()) return false;
        String normalizedValue = value.toLowerCase(Locale.ROOT);
        for (String phrase : phrases) {
            String normalizedPhrase = phrase.toLowerCase(Locale.ROOT);
            int start = 0;
            while (start < normalizedValue.length()) {
                int index = normalizedValue.indexOf(normalizedPhrase, start);
                if (index < 0) break;
                String prefix = normalizedValue.substring(Math.max(0, index - 6), index);
                if (isNegationPrefix(prefix)) return true;
                start = index + normalizedPhrase.length();
            }
        }
        return false;
    }

    private static boolean isNegationPrefix(String prefix) {
        return prefix.endsWith("不要") || prefix.endsWith("不要任何") || prefix.endsWith("不含")
                || prefix.endsWith("不包括") || prefix.endsWith("不想要") || prefix.endsWith("不需要")
                || prefix.endsWith("排除") || prefix.endsWith("去掉") || prefix.endsWith("别要")
                || prefix.endsWith("不是") || prefix.endsWith("别");
    }

    private static boolean containsNegation(String prefix) {
        return prefix.endsWith("不要") || prefix.endsWith("不要任何") || prefix.endsWith("不含")
                || prefix.endsWith("不包括") || prefix.endsWith("不想要") || prefix.endsWith("不需要")
                || prefix.endsWith("排除") || prefix.endsWith("别要") || prefix.endsWith("别");
    }

    private static boolean hasValue(String value) {
        return value != null && !value.isBlank();
    }
}
