package com.example.ykdsummer.fashion.domain;

import java.util.List;
import java.util.Set;

/** Structured AND criteria for a single user's confirmed wardrobe. */
public record WardrobeSearchCriteria(
        Set<String> categoryCodes,
        String color,
        Set<String> styleTags,
        String fitCode,
        String patternCode,
        Set<String> seasonTags,
        Set<String> occasionTags,
        String silhouetteCode,
        String lengthCode,
        String material,
        Set<String> excludedCategoryCodes,
        Set<String> excludedColors,
        Set<String> excludedMaterials,
        List<FashionQueryPredicate> predicates
) {
    /** Removes only the requested positive color. All exclusions and other predicates survive. */
    public WardrobeSearchCriteria withoutPositiveColor() {
        return new WardrobeSearchCriteria(categoryCodes,"",styleTags,fitCode,patternCode,seasonTags,occasionTags,
            silhouetteCode,lengthCode,material,excludedCategoryCodes,excludedColors,excludedMaterials,
            predicates.stream().filter(p->p.attribute()!=FashionQueryPredicate.Attribute.COLOR
                ||p.polarity()!=FashionQueryPredicate.Polarity.INCLUDE).toList());
    }
    public WardrobeSearchCriteria {
        categoryCodes = categoryCodes == null ? Set.of() : Set.copyOf(categoryCodes);
        color = token(color);
        styleTags = values(styleTags);
        fitCode = token(fitCode);
        patternCode = token(patternCode);
        seasonTags = values(seasonTags);
        occasionTags = values(occasionTags);
        silhouetteCode = token(silhouetteCode);
        lengthCode = token(lengthCode);
        material = token(material);
        excludedCategoryCodes = values(excludedCategoryCodes);
        excludedColors = values(excludedColors);
        excludedMaterials = values(excludedMaterials);
        predicates = predicates == null ? List.of() : predicates.stream().distinct().toList();
        if(excludedColors.stream().anyMatch(v->!FashionColorTaxonomy.recognized(v)&&!Set.of("DARK","LIGHT").contains(v)))
            throw new IllegalArgumentException("Unknown excluded color");
    }

    public WardrobeSearchCriteria(
            Set<String> categoryCodes, String color, Set<String> styleTags, String fitCode, String patternCode,
            Set<String> seasonTags, Set<String> occasionTags, String silhouetteCode, String lengthCode,
            String material, Set<String> excludedCategoryCodes, Set<String> excludedColors,
            Set<String> excludedMaterials
    ) {
        this(categoryCodes, color, styleTags, fitCode, patternCode, seasonTags, occasionTags,
                silhouetteCode, lengthCode, material, excludedCategoryCodes, excludedColors,
                excludedMaterials, List.of());
    }

    public WardrobeSearchCriteria(
            Set<String> categoryCodes, String color, Set<String> styleTags, String fitCode, String patternCode,
            Set<String> seasonTags, Set<String> occasionTags, String material
    ) {
        this(categoryCodes, color, styleTags, fitCode, patternCode, seasonTags, occasionTags, "", "", material,
                Set.of(), Set.of(), Set.of());
    }

    /** Compatibility constructor for callers that provide exclusions but no silhouette/length filter. */
    public WardrobeSearchCriteria(
            Set<String> categoryCodes, String color, Set<String> styleTags, String fitCode, String patternCode,
            Set<String> seasonTags, Set<String> occasionTags, String material,
            Set<String> excludedCategoryCodes, Set<String> excludedColors, Set<String> excludedMaterials
    ) {
        this(categoryCodes, color, styleTags, fitCode, patternCode, seasonTags, occasionTags, "", "", material,
                excludedCategoryCodes, excludedColors, excludedMaterials);
    }

    public static WardrobeSearchCriteria from(
            String category, String color, List<String> styles, String fit, String pattern,
            List<String> seasons, List<String> occasions, String material
    ) {
        return new WardrobeSearchCriteria(categories(category), color, asSet(styles), fit, pattern,
                asSet(seasons), asSet(occasions), "", "", material, Set.of(), Set.of(), Set.of());
    }

    public static WardrobeSearchCriteria from(
            String category, String color, List<String> styles, String fit, String pattern,
            List<String> seasons, List<String> occasions, String material,
            List<String> excludedCategories, List<String> excludedColors, List<String> excludedMaterials
    ) {
        return new WardrobeSearchCriteria(categories(category), color, asSet(styles), fit, pattern,
                asSet(seasons), asSet(occasions), "", "", material, asSet(excludedCategories),
                asSet(excludedColors), asSet(excludedMaterials));
    }

    /** Builds structured pattern exclusions for incremental natural-language searches. */
    public static WardrobeSearchCriteria from(
            String category, String color, List<String> styles, String fit, String pattern,
            List<String> seasons, List<String> occasions, String material,
            List<String> excludedCategories, List<String> excludedColors, List<String> excludedMaterials,
            Set<String> excludedPatterns
    ) {
        List<FashionQueryPredicate> predicates = excludedPatterns == null ? List.of()
                : excludedPatterns.stream().map(value -> new FashionQueryPredicate(
                        FashionQueryPredicate.Attribute.PATTERN,
                        FashionQueryPredicate.Polarity.EXCLUDE,
                        value, FashionQueryPredicate.Strength.HARD, "user exclusion")).toList();
        return new WardrobeSearchCriteria(categories(category), color, asSet(styles), fit, pattern,
                asSet(seasons), asSet(occasions), "", "", material,
                asSet(excludedCategories), asSet(excludedColors), asSet(excludedMaterials), predicates);
    }

    public boolean hasFilters() {
        return !categoryCodes.isEmpty() || !color.isBlank() || !styleTags.isEmpty() || !fitCode.isBlank()
                || !patternCode.isBlank() || !seasonTags.isEmpty() || !occasionTags.isEmpty() || !material.isBlank()
                || !silhouetteCode.isBlank() || !lengthCode.isBlank()
                || !excludedCategoryCodes.isEmpty() || !excludedColors.isEmpty() || !excludedMaterials.isEmpty()
                || !predicates.isEmpty();
    }

    /** Every supplied condition is an AND condition; multi-value tags must all be present. */
    public boolean matches(WardrobeItem item) {
        if (item == null) return false;
        boolean colorRequired=!color.isBlank()||!excludedColors.isEmpty()||predicates.stream().anyMatch(p->p.attribute()==FashionQueryPredicate.Attribute.COLOR);
        boolean strictColor=color.startsWith("EXACT:")||!excludedColors.isEmpty()
            ||predicates.stream().anyMatch(p->p.attribute()==FashionQueryPredicate.Attribute.COLOR&&p.polarity()==FashionQueryPredicate.Polarity.EXCLUDE);
        if(colorRequired&&!(strictColor?FashionColorPolicy.strictEvidenceUsable(item.attributesJson(),!excludedColors.isEmpty()
            ||predicates.stream().anyMatch(p->p.attribute()==FashionQueryPredicate.Attribute.COLOR&&p.polarity()==FashionQueryPredicate.Polarity.EXCLUDE))
            :FashionPreferredColorMatching.usable(item.colorPrimary(),item.attributesJson())))return false;
        if(!fineExclusionsAccept(item.colorPrimary(),item.secondaryColors(),item.attributesJson()))return false;
        return matches(item.parentCategoryCode(), item.categoryCode(), item.colorPrimary(), item.secondaryColors(),
                item.styleTags(), item.fitCode(), item.patternCode(), item.seasonTags(), item.occasionTags(),
                "", "", item.material().isBlank() ? List.of() : List.of(item.material()))
                && matchesPredicates(item.parentCategoryCode(), item.categoryCode(), item.colorPrimary(),
                item.secondaryColors(), item.styleTags(), item.fitCode(), item.patternCode(), "", "",
                item.material().isBlank() ? List.of() : List.of(item.material()), "", "", "", "", "", "");
    }

    private boolean fineExclusionsAccept(String primary,List<String> secondary,String attributes){
        var excluded=new java.util.LinkedHashSet<>(excludedColors);
        predicates.stream().filter(p->p.attribute()==FashionQueryPredicate.Attribute.COLOR&&p.polarity()==FashionQueryPredicate.Polarity.EXCLUDE&&p.strength()==FashionQueryPredicate.Strength.HARD).forEach(p->excluded.add(p.value()));
        var actual=new java.util.ArrayList<String>();actual.add(primary);if(secondary!=null)actual.addAll(secondary);actual.addAll(FashionColorPolicy.extraColors(attributes));
        return excluded.stream().filter(FashionColorTaxonomy::recognized).filter(c->!FashionColorTaxonomy.code(c).equals(FashionColorTaxonomy.family(c)))
            .allMatch(c->actual.stream().allMatch(a->FashionColorPolicy.fineEvidenceUsable(c,a,attributes)));
    }
    public boolean matches(FashionReferenceGarment garment) {
        if (garment == null) return false;
        return matchesHard(garment) && matches(garment.categoryCode(), garment.subCategoryCode(), garment.colorPrimary(),
                garment.secondaryColors(), garment.styleTags(), garment.fitCode(), garment.patternCode(),
                garment.seasonTags(), garment.occasionTags(), garment.silhouetteCode(), garment.lengthCode(),
                garment.materialTags())
                && matchesPredicates(garment.categoryCode(), garment.subCategoryCode(), garment.colorPrimary(),
                garment.secondaryColors(), garment.styleTags(), garment.fitCode(), garment.patternCode(),
                garment.silhouetteCode(), garment.lengthCode(), garment.materialTags(), garment.sleeveCode(),
                garment.collarCode(), garment.closureCode(), garment.legShapeCode(), garment.thicknessCode(),
                garment.breathabilityCode());
    }

    /**
     * Applies only non-relaxable facts. Style, fit, season, occasion and legacy
     * silhouette remain available to reranking but cannot remove a candidate.
     */
    public boolean matchesHard(FashionReferenceGarment garment) {
        if(garment==null)return false;
        boolean colorRequired=!color.isBlank()||!excludedColors.isEmpty()||predicates.stream().anyMatch(p->p.attribute()==FashionQueryPredicate.Attribute.COLOR);
        if(colorRequired&&!(color.startsWith("EXACT:")?FashionColorPolicy.strictEvidenceUsable(garment.attributesJson(),false)
            :FashionPreferredColorMatching.usable(garment.colorPrimary(),garment.attributesJson())))return false;
        boolean colorExcluded=!excludedColors.isEmpty()||predicates.stream().anyMatch(p->p.attribute()==FashionQueryPredicate.Attribute.COLOR
            &&p.polarity()==FashionQueryPredicate.Polarity.EXCLUDE);
        if(colorExcluded&&(!FashionColorPolicy.negativeEvidenceUsable(garment.attributesJson())
            ||!FashionColorTaxonomy.recognized(garment.colorPrimary())
            ||FashionColorPolicy.extraColors(garment.attributesJson()).stream().anyMatch(c->excludedColors.stream().anyMatch(e->FashionColorTaxonomy.matches(e,c))
                ||predicates.stream().anyMatch(p->p.attribute()==FashionQueryPredicate.Attribute.COLOR&&p.polarity()==FashionQueryPredicate.Polarity.EXCLUDE&&FashionColorTaxonomy.matches(p.value(),c)))))return false;
        if (garment == null) return false;
        if(!fineExclusionsAccept(garment.colorPrimary(),garment.secondaryColors(),garment.attributesJson()))return false;
        if(containsAnyColor(excludedColors,garment.colorPrimary(),garment.secondaryColors()))return false;
        if (!predicates.isEmpty()) {
            return matchesPredicates(garment.categoryCode(), garment.subCategoryCode(), garment.colorPrimary(),
                    garment.secondaryColors(), garment.styleTags(), garment.fitCode(), garment.patternCode(),
                    garment.silhouetteCode(), garment.lengthCode(), garment.materialTags(), garment.sleeveCode(),
                    garment.collarCode(), garment.closureCode(), garment.legShapeCode(), garment.thicknessCode(),
                    garment.breathabilityCode());
        }
        return (categoryCodes.isEmpty() || categoryCodes.contains(token(garment.categoryCode()))
                || categoryCodes.contains(token(garment.subCategoryCode())))
                && !matchesAny(excludedCategoryCodes, garment.categoryCode(), garment.subCategoryCode())
                && (color.isBlank() || colorMatches(garment.colorPrimary(), garment.secondaryColors()))
                && !containsAnyColor(excludedColors, garment.colorPrimary(), garment.secondaryColors())
                && (patternCode.isBlank() || patternMatches(garment.patternCode()))
                && (lengthCode.isBlank() || lengthCode.equals(token(garment.lengthCode())))
                && (material.isBlank() || matchesMaterial(garment.materialTags(), material))
                && !containsAny(garment.materialTags(), excludedMaterials);
    }

    /** Standard reason code for the first known hard-predicate failure. */
    public String hardMismatchReason(FashionReferenceGarment garment) {
        if (garment == null) return "INVALID_CANDIDATE";
        for (FashionQueryPredicate predicate : predicates) {
            if (predicate.strength() != FashionQueryPredicate.Strength.HARD) continue;
            boolean known = known(predicate.attribute(), garment.categoryCode(), garment.subCategoryCode(),
                    garment.colorPrimary(), garment.secondaryColors(), garment.styleTags(), garment.fitCode(),
                    garment.patternCode(), garment.silhouetteCode(), garment.lengthCode(), garment.materialTags(),
                    garment.sleeveCode(), garment.collarCode(), garment.closureCode(), garment.legShapeCode(),
                    garment.thicknessCode(), garment.breathabilityCode());
            boolean matches = predicateMatches(predicate, garment.categoryCode(), garment.subCategoryCode(),
                    garment.colorPrimary(), garment.secondaryColors(), garment.styleTags(), garment.fitCode(),
                    garment.patternCode(), garment.silhouetteCode(), garment.lengthCode(), garment.materialTags(),
                    garment.sleeveCode(), garment.collarCode(), garment.closureCode(), garment.legShapeCode(),
                    garment.thicknessCode(), garment.breathabilityCode());
            if (predicate.polarity() == FashionQueryPredicate.Polarity.INCLUDE && !matches) {
                return includeMismatchReason(predicate.attribute());
            }
            if (predicate.polarity() == FashionQueryPredicate.Polarity.EXCLUDE && known && matches) {
                return exclusionReason(predicate.attribute());
            }
        }
        return "";
    }

    public boolean matches(FashionReferenceLook look) {
        return look != null && look.garments().stream().anyMatch(this::matches);
    }

    private boolean matches(
            String parentCategory, String subCategory, String primaryColor, List<String> secondaryColors,
            List<String> styles, String fit, String pattern, List<String> seasons, List<String> occasions,
            String silhouette, String length, List<String> materials
    ) {
        return (categoryCodes.isEmpty() || categoryCodes.contains(token(parentCategory))
                || categoryCodes.contains(token(subCategory)))
                && !matchesAny(excludedCategoryCodes, parentCategory, subCategory)
                && (color.isBlank() || colorMatches(primaryColor, secondaryColors))
                && !containsAnyColor(excludedColors, primaryColor, secondaryColors)
                && containsAll(styles, styleTags)
                && (fitCode.isBlank() || fitCode.equals(token(fit)))
                && (patternCode.isBlank() || patternMatches(pattern))
                && (silhouetteCode.isBlank() || silhouetteCode.equals(token(silhouette)))
                && (lengthCode.isBlank() || lengthCode.equals(token(length)))
                && containsAll(seasons, seasonTags)
                && containsAll(occasions, occasionTags)
                && (material.isBlank() || matchesMaterial(materials, material))
                && !containsAny(materials, excludedMaterials);
    }

    public String summary() {
        List<String> parts = new java.util.ArrayList<>();
        if (!categoryCodes.isEmpty()) parts.add("类目=" + String.join("/", categoryCodes));
        if (!color.isBlank()) parts.add("颜色=" + color);
        if (!styleTags.isEmpty()) parts.add("风格=" + String.join("+", styleTags));
        if (!fitCode.isBlank()) parts.add("版型=" + fitCode);
        if (!patternCode.isBlank()) parts.add("图案=" + patternCode);
        if (!seasonTags.isEmpty()) parts.add("季节=" + String.join("+", seasonTags));
        if (!occasionTags.isEmpty()) parts.add("场景=" + String.join("+", occasionTags));
        if (!silhouetteCode.isBlank()) parts.add("廓形=" + silhouetteCode);
        if (!lengthCode.isBlank()) parts.add("长度=" + lengthCode);
        if (!material.isBlank()) parts.add("材质=" + material);
        if (!excludedCategoryCodes.isEmpty()) parts.add("排除类目=" + String.join("/", excludedCategoryCodes));
        if (!excludedColors.isEmpty()) parts.add("排除颜色=" + String.join("/", excludedColors));
        if (!excludedMaterials.isEmpty()) parts.add("排除材质=" + String.join("/", excludedMaterials));
        if (!predicates.isEmpty()) parts.add("结构化谓词=" + predicates.stream()
                .map(FashionQueryPredicate::summary).collect(java.util.stream.Collectors.joining("; ")));
        return parts.isEmpty() ? "全部单品" : String.join("，", parts);
    }

    public String sleeveCode() { return included(FashionQueryPredicate.Attribute.SLEEVE); }
    public String collarCode() { return included(FashionQueryPredicate.Attribute.COLLAR); }
    public String closureCode() { return included(FashionQueryPredicate.Attribute.CLOSURE); }
    public String legShapeCode() { return included(FashionQueryPredicate.Attribute.LEG_SHAPE); }
    public Set<String> excludedPatternCodes() { return excluded(FashionQueryPredicate.Attribute.PATTERN); }
    public Set<String> excludedSleeveCodes() { return excluded(FashionQueryPredicate.Attribute.SLEEVE); }
    public Set<String> excludedCollarCodes() { return excluded(FashionQueryPredicate.Attribute.COLLAR); }
    public Set<String> excludedClosureCodes() { return excluded(FashionQueryPredicate.Attribute.CLOSURE); }
    public Set<String> excludedLegShapeCodes() { return excluded(FashionQueryPredicate.Attribute.LEG_SHAPE); }

    private String included(FashionQueryPredicate.Attribute attribute) {
        return predicates.stream().filter(value -> value.attribute() == attribute
                        && value.polarity() == FashionQueryPredicate.Polarity.INCLUDE
                        && value.strength() == FashionQueryPredicate.Strength.HARD)
                .map(FashionQueryPredicate::value).findFirst().orElse("");
    }

    private Set<String> excluded(FashionQueryPredicate.Attribute attribute) {
        return predicates.stream().filter(value -> value.attribute() == attribute
                        && value.polarity() == FashionQueryPredicate.Polarity.EXCLUDE
                        && value.strength() == FashionQueryPredicate.Strength.HARD)
                .map(FashionQueryPredicate::value)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private boolean matchesPredicates(String parentCategory, String subCategory, String primaryColor,
            List<String> secondaryColors, List<String> styles, String fit, String pattern, String silhouette,
            String length, List<String> materials, String sleeve, String collar, String closure, String legShape,
            String thickness, String breathability) {
        for (FashionQueryPredicate predicate : predicates) {
            if (predicate.strength() != FashionQueryPredicate.Strength.HARD) continue;
            boolean known = known(predicate.attribute(), parentCategory, subCategory, primaryColor, secondaryColors,
                    styles, fit, pattern, silhouette, length, materials, sleeve, collar, closure, legShape,
                    thickness, breathability);
            boolean matches = predicateMatches(predicate, parentCategory, subCategory, primaryColor, secondaryColors,
                    styles, fit, pattern, silhouette, length, materials, sleeve, collar, closure, legShape,
                    thickness, breathability);
            if (predicate.polarity() == FashionQueryPredicate.Polarity.INCLUDE && !matches) return false;
            if (predicate.polarity() == FashionQueryPredicate.Polarity.EXCLUDE && known && matches) return false;
        }
        return true;
    }

    private static boolean known(FashionQueryPredicate.Attribute attribute, String parentCategory,
            String subCategory, String primaryColor, List<String> secondaryColors, List<String> styles,
            String fit, String pattern, String silhouette, String length, List<String> materials,
            String sleeve, String collar, String closure, String legShape, String thickness,
            String breathability) {
        return switch (attribute) {
            case CATEGORY -> knownAny(parentCategory, subCategory);
            case COLOR -> knownAny(primaryColor) || knownList(secondaryColors);
            case STYLE -> knownList(styles);
            case FIT -> knownAny(fit);
            case PATTERN -> knownAny(pattern);
            case SILHOUETTE -> knownAny(silhouette);
            case LENGTH -> knownAny(length);
            case MATERIAL -> knownList(materials);
            case SLEEVE -> knownAny(sleeve);
            case COLLAR -> knownAny(collar);
            case CLOSURE -> knownAny(closure);
            case LEG_SHAPE -> knownAny(legShape);
            case THICKNESS -> knownAny(thickness);
            case BREATHABILITY -> knownAny(breathability);
        };
    }

    private static boolean predicateMatches(FashionQueryPredicate predicate, String parentCategory,
            String subCategory, String primaryColor, List<String> secondaryColors, List<String> styles,
            String fit, String pattern, String silhouette, String length, List<String> materials,
            String sleeve, String collar, String closure, String legShape, String thickness,
            String breathability) {
        String expected = predicate.value();
        return switch (predicate.attribute()) {
            case CATEGORY -> categoryPredicateMatches(expected, parentCategory, subCategory);
            case COLOR -> colorPredicateMatches(expected, primaryColor, secondaryColors);
            case STYLE -> stylePredicateMatches(expected, styles);
            case FIT -> fitMatches(expected, fit);
            case PATTERN -> patternValueMatches(expected, pattern);
            case SILHOUETTE -> expected.equals(token(silhouette));
            case LENGTH -> FashionAttributeCatalog.matches("LENGTH",FashionAttributeCatalog.garmentCategory(parentCategory,subCategory),expected,length);
            case MATERIAL -> matchesMaterial(materials, expected);
            case SLEEVE -> expected.equals(token(sleeve));
            case COLLAR -> expected.equals(token(collar));
            case CLOSURE -> expected.equals(token(closure));
            case LEG_SHAPE -> expected.equals(token(legShape));
            case THICKNESS -> expected.equals(token(thickness));
            case BREATHABILITY -> expected.equals(token(breathability));
        };
    }

    private static String includeMismatchReason(FashionQueryPredicate.Attribute attribute) {
        return switch (attribute) {
            case CATEGORY -> "CATEGORY_MISMATCH";
            case COLOR -> "COLOR_MISMATCH";
            case STYLE -> "STYLE_MISMATCH";
            case FIT, SILHOUETTE -> "FIT_MISMATCH";
            case PATTERN -> "PATTERN_MISMATCH";
            case LENGTH -> "LENGTH_MISMATCH";
            case MATERIAL -> "MATERIAL_MISMATCH";
            case SLEEVE -> "SLEEVE_MISMATCH";
            case COLLAR -> "COLLAR_MISMATCH";
            case CLOSURE -> "CLOSURE_MISMATCH";
            case LEG_SHAPE -> "LEG_SHAPE_MISMATCH";
            case THICKNESS -> "THICKNESS_MISMATCH";
            case BREATHABILITY -> "BREATHABILITY_MISMATCH";
        };
    }

    private static String exclusionReason(FashionQueryPredicate.Attribute attribute) {
        return switch (attribute) {
            case CATEGORY -> "EXCLUDED_SUBCATEGORY";
            case COLOR -> "EXCLUDED_COLOR";
            case STYLE -> "EXCLUDED_STYLE";
            case FIT, SILHOUETTE -> "EXCLUDED_FIT";
            case PATTERN -> "EXCLUDED_PATTERN";
            case LENGTH -> "EXCLUDED_LENGTH";
            case MATERIAL -> "EXCLUDED_MATERIAL";
            case SLEEVE -> "EXCLUDED_SLEEVE";
            case COLLAR -> "EXCLUDED_COLLAR";
            case CLOSURE -> "EXCLUDED_CLOSURE";
            case LEG_SHAPE -> "EXCLUDED_LEG_SHAPE";
            case THICKNESS -> "EXCLUDED_THICKNESS";
            case BREATHABILITY -> "EXCLUDED_BREATHABILITY";
        };
    }

    private static boolean categoryPredicateMatches(String expected, String parent, String subCategory) {
        return categories(expected).contains(token(parent)) || categories(expected).contains(token(subCategory));
    }

    private static boolean colorPredicateMatches(String expected, String primary, List<String> secondary) {
        if (isCompoundColor(expected)) return compoundColorMatches(expected, primary, secondary);
        Set<String> variants = predicateColorVariants(expected);
        return variants.contains(token(primary)) || secondary != null
                && secondary.stream().map(WardrobeSearchCriteria::token).anyMatch(variants::contains);
    }

    static boolean colorMatches(String expected, String primary, List<String> secondary) {
        if (isCompoundColor(expected)) return compoundColorMatches(expected, primary, secondary);
        Set<String> variants = FashionAttributeNormalizer.colorVariants(expected);
        return variants.contains(token(primary)) || secondary != null && secondary.stream()
                .map(WardrobeSearchCriteria::token).anyMatch(variants::contains);
    }

    private static boolean isCompoundColor(String expected) {
        return Set.of("GRAY_WHITE", "BLACK_GRAY", "BLACK_WHITE", "BLUE_WHITE")
                .contains(token(expected));
    }

    private static boolean compoundColorMatches(String expected, String primary, List<String> secondary) {
        Set<String> actual = new java.util.LinkedHashSet<>();
        actual.add(token(primary));
        if (secondary != null) secondary.stream().map(WardrobeSearchCriteria::token).forEach(actual::add);
        return switch (token(expected)) {
            case "GRAY_WHITE" -> hasAny(actual, FashionAttributeNormalizer.colorVariants("GRAY"))
                    && hasAny(actual, FashionAttributeNormalizer.colorVariants("WHITE"));
            case "BLACK_GRAY" -> hasAny(actual, FashionAttributeNormalizer.colorVariants("BLACK"))
                    && hasAny(actual, FashionAttributeNormalizer.colorVariants("GRAY"));
            case "BLACK_WHITE" -> hasAny(actual, FashionAttributeNormalizer.colorVariants("BLACK"))
                    && hasAny(actual, FashionAttributeNormalizer.colorVariants("WHITE"));
            case "BLUE_WHITE" -> hasAny(actual, FashionAttributeNormalizer.colorVariants("BLUE"))
                    && hasAny(actual, FashionAttributeNormalizer.colorVariants("WHITE"));
            default -> false;
        };
    }

    private static boolean hasAny(Set<String> actual, Set<String> expected) {
        return actual.stream().anyMatch(expected::contains);
    }

    private static Set<String> predicateColorVariants(String expected) {
        return switch (token(expected)) {
            case "GRAY_WHITE" -> union(FashionAttributeNormalizer.colorVariants("GRAY"),
                    FashionAttributeNormalizer.colorVariants("WHITE"));
            case "BLACK_GRAY" -> union(Set.of("BLACK"), FashionAttributeNormalizer.colorVariants("GRAY"));
            case "BLACK_WHITE" -> union(Set.of("BLACK"), FashionAttributeNormalizer.colorVariants("WHITE"));
            case "BLUE_WHITE" -> union(FashionAttributeNormalizer.colorVariants("BLUE"),
                    FashionAttributeNormalizer.colorVariants("WHITE"));
            default -> FashionAttributeNormalizer.colorVariants(expected);
        };
    }

    private static boolean stylePredicateMatches(String expected, List<String> styles) {
        Set<String> actual = FashionAttributeNormalizer.tokens(styles);
        if ("ATHLEISURE".equals(expected)) return actual.contains("ATHLEISURE") || actual.contains("SPORTY")
                || actual.contains("SPORT");
        return actual.contains(expected);
    }

    private static boolean patternValueMatches(String expected, String actual) {
        Set<String> variants = switch (expected) {
            case "CHECKED" -> Set.of("CHECKED", "PLAID");
            case "PRINT" -> Set.of("PRINT", "PRINTED", "GRAPHIC", "LETTER");
            default -> Set.of(expected);
        };
        return variants.contains(token(actual));
    }

    private static boolean knownAny(String... values) {
        for (String value : values) {
            String normalized = token(value);
            if (!normalized.isBlank() && !"UNKNOWN".equals(normalized)) return true;
        }
        return false;
    }

    private static boolean knownList(List<String> values) {
        return values != null && values.stream().anyMatch(WardrobeSearchCriteria::knownAny);
    }

    private static Set<String> union(Set<String> left, Set<String> right) {
        Set<String> values = new java.util.LinkedHashSet<>(left);
        values.addAll(right);
        return Set.copyOf(values);
    }

    private static boolean containsAll(List<String> actual, Set<String> expected) {
        if (expected.isEmpty()) return true;
        Set<String> actualValues = FashionAttributeNormalizer.tokens(actual);
        return actualValues.containsAll(expected);
    }

    private static boolean contains(List<String> actual, String expected) {
        return actual != null && actual.stream().map(WardrobeSearchCriteria::token).anyMatch(expected::equals);
    }

    private boolean colorMatches(String primary, List<String> secondary) {
        return colorMatches(color, primary, secondary);
    }

    private boolean patternMatches(String actual) {
        Set<String> variants = switch (patternCode) {
            case "CHECKED" -> Set.of("CHECKED", "PLAID");
            case "PRINT" -> Set.of("PRINT", "PRINTED", "GRAPHIC", "LETTER");
            default -> Set.of(patternCode);
        };
        return variants.contains(token(actual));
    }

    private static boolean matchesMaterial(List<String> actual, String expected) {
        if (actual == null) return false;
        String normalizedExpected = token(expected);
        if ("KNIT".equals(normalizedExpected)) {
            return actual.stream().map(WardrobeSearchCriteria::token)
                    .anyMatch(value -> Set.of("KNIT", "KNIT_UNSPECIFIED", "KNITTED", "KNITWEAR").contains(value));
        }
        if ("DENIM".equals(normalizedExpected)) {
            return actual.stream().map(WardrobeSearchCriteria::token)
                    .anyMatch(value -> value.equals("DENIM") || value.contains("DENIM") || value.contains("JEAN"));
        }
        if ("COTTON".equals(normalizedExpected)) {
            return actual.stream().map(WardrobeSearchCriteria::token)
                    .anyMatch(value -> value.equals("COTTON") || value.startsWith("COTTON_"));
        }
        return contains(actual, normalizedExpected);
    }

    private static boolean fitMatches(String expected, String actual) {
        String expectedToken = token(expected);
        String actualToken = token(actual);
        if ("RELAXED".equals(expectedToken)) {
            return Set.of("RELAXED", "OVERSIZED").contains(actualToken);
        }
        return expectedToken.equals(actualToken);
    }

    private static boolean containsAny(List<String> actual, Set<String> expected) {
        return actual != null && expected.stream().anyMatch(value -> matchesMaterial(actual, value));
    }

    private static boolean containsAnyColor(Set<String> expected, String primary, List<String> secondary) {
        if (expected.isEmpty()) return false;
        Set<String> variants = expected.stream()
                .flatMap(value -> FashionAttributeNormalizer.colorVariants(value).stream())
                .collect(java.util.stream.Collectors.toSet());
        return variants.contains(token(primary)) || (secondary != null && secondary.stream()
                .map(WardrobeSearchCriteria::token).anyMatch(variants::contains));
    }

    private static boolean matchesAny(Set<String> expected, String... actual) {
        if (expected.isEmpty()) return false;
        for (String value : actual) if (expected.contains(token(value))) return true;
        return false;
    }

    public static Set<String> categories(String value) {
        return switch (token(value)) {
            case "TOP" -> Set.of("TOP", "T_SHIRT", "SHIRT", "BLOUSE", "KNITWEAR", "SWEATER", "POLO",
                    "POLO_SHIRT", "KNIT_TOP", "CARDIGAN", "HOODIE", "SWEATSHIRT", "VEST", "TANK_TOP",
                    "CAMISOLE", "OVERSHIRT", "LONG_SLEEVE_TOP", "OTHER_TOP", "UNKNOWN_TOP");
            case "OUTERWEAR" -> Set.of("OUTERWEAR", "JACKET", "DENIM_JACKET", "LEATHER_JACKET", "BLAZER",
                    "TRENCH_COAT", "COAT", "DOWN_JACKET", "PUFFER_JACKET", "CARDIGAN", "WINDBREAKER",
                    "OTHER_OUTERWEAR", "UNKNOWN_OUTERWEAR");
            case "BOTTOM" -> Set.of("BOTTOM", "JEANS", "STRAIGHT_PANTS", "SKIRT", "CASUAL_PANTS",
                    "CARGO_PANTS", "TROUSERS", "SWEATPANTS", "LEGGINGS", "SHORTS", "DENIM_SHORTS",
                    "OTHER_BOTTOM", "UNKNOWN_BOTTOM");
            case "PANTS" -> Set.of("JEANS", "STRAIGHT_PANTS", "CASUAL_PANTS", "CARGO_PANTS", "TROUSERS",
                    "SWEATPANTS", "LEGGINGS");
            case "ONE_PIECE" -> Set.of("ONE_PIECE", "DRESS", "JUMPSUIT", "ROMPER");
            case "SHORTS" -> Set.of("SHORTS", "DENIM_SHORTS");
            case "SWEATSHIRT_FAMILY" -> Set.of("HOODIE", "SWEATSHIRT");
            case "POLO", "POLO_FAMILY" -> Set.of("POLO", "POLO_SHIRT");
            case "JACKET" -> Set.of("JACKET", "DENIM_JACKET");
            case "SHOES" -> Set.of("SHOES", "SNEAKERS", "LOAFERS", "BOOTS", "SANDALS");
            case "ACCESSORY" -> Set.of("ACCESSORY", "HAT", "BELT");
            case "" -> Set.of();
            default -> Set.of(token(value));
        };
    }

    private static Set<String> asSet(List<String> values) {
        return FashionAttributeNormalizer.tokens(values);
    }

    private static Set<String> values(Set<String> values) {
        return FashionAttributeNormalizer.tokens(values);
    }

    private static String token(String value) {
        return FashionAttributeNormalizer.token(value);
    }
}
