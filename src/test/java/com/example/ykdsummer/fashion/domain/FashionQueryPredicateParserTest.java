package com.example.ykdsummer.fashion.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Regression coverage for structured predicate parsing and conflicts. */
class FashionQueryPredicateParserTest {

    @Test
    void parsesScopedNegationAndKeepsLaterPositiveColor() {
        FashionQueryPredicateParser.ParseResult parsed = FashionQueryPredicateParser.parse("不要黑色，找白色裤子");
        assertThat(parsed.predicates()).isEmpty();

        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(new FashionProductSearch(
                "不要黑色，找白色裤子", null, "WHITE", null, null, null, null, null, null, 5,
                new FashionSearchExclusions(java.util.Set.of(), java.util.Set.of("BLACK"), java.util.Set.of())));

        assertThat(resolved.criteria().color()).isEqualTo("WHITE");
        assertThat(resolved.criteria().excludedColors()).contains("BLACK");
        assertThat(resolved.requiresClarification()).isFalse();
    }

    @Test
    void mapsNegativeHoodAndPatternIntoVisiblePredicates() {
        FashionResolvedSearch hood = resolve("不要连帽的黑色卫衣");
        FashionResolvedSearch pattern = resolve("不要纯色的白色短袖");

        assertThat(hood.criteria().excludedCollarCodes()).containsExactly("HOODED");
        assertThat(hood.criteria().summary()).contains("COLLAR EXCLUDE HOODED");
        assertThat(pattern.criteria().excludedPatternCodes()).containsExactly("SOLID");
        assertThat(pattern.criteria().sleeveCode()).isEqualTo("SHORT_SLEEVE");
        assertThat(pattern.criteria().summary()).contains("PATTERN EXCLUDE SOLID", "SLEEVE INCLUDE SHORT_SLEEVE");
    }

    @Test
    void excludesCargoPantsWithoutDroppingThePositiveLongPantsFamily() {
        FashionResolvedSearch resolved = resolve("不要工装裤的黑色长裤");

        assertThat(resolved.criteria().categoryCodes()).contains("JEANS", "CASUAL_PANTS", "TROUSERS");
        assertThat(resolved.criteria().excludedCategoryCodes()).containsExactly("CARGO_PANTS");
        assertThat(resolved.criteria().summary()).contains("CATEGORY EXCLUDE CARGO_PANTS");
    }

    @Test
    void makesCompoundColorAHardConstraintInsteadOfAllowingSingleColorMatches() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(new FashionProductSearch(
                "灰白迷彩工装裤", null, "GRAY_WHITE", null, null, null, null, null, null, 5));

        assertThat(resolved.criteria().color()).isEqualTo("GRAY_WHITE");
        assertThat(resolved.criteria().predicates()).anySatisfy(predicate -> {
            assertThat(predicate.attribute()).isEqualTo(FashionQueryPredicate.Attribute.COLOR);
            assertThat(predicate.value()).isEqualTo("GRAY_WHITE");
            assertThat(predicate.strength()).isEqualTo(FashionQueryPredicate.Strength.HARD);
        });
        assertThat(resolved.criteria().patternCode()).isEqualTo("CAMOUFLAGE");
    }

    @Test
    void keepsBlackWhiteAsOneCompoundHardColorPredicate() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(new FashionProductSearch(
                "黑白条纹衬衫", null, "BLACK_WHITE", null, null, null, null, null, null, 5));

        assertThat(resolved.criteria().color()).isEqualTo("BLACK_WHITE");
        assertThat(resolved.criteria().predicates()).filteredOn(predicate ->
                        predicate.attribute() == FashionQueryPredicate.Attribute.COLOR)
                .singleElement().satisfies(predicate -> {
                    assertThat(predicate.value()).isEqualTo("BLACK_WHITE");
                    assertThat(predicate.strength()).isEqualTo(FashionQueryPredicate.Strength.HARD);
                });
        assertThat(resolved.conflicts()).isEmpty();
    }

    @Test
    void normalizesSportyPhrasesAndSeparatesSleeveFromGarmentLength() {
        for (String phrase : List.of("运动风", "运动款", "运动感")) {
            assertThat(resolve(phrase + "上衣").criteria().predicates()).as(phrase)
                    .anyMatch(predicate -> predicate.attribute() == FashionQueryPredicate.Attribute.STYLE
                            && predicate.value().equals("ATHLEISURE")
                            && predicate.strength() == FashionQueryPredicate.Strength.SOFT);
        }
        FashionResolvedSearch resolved = resolve("短款长袖上衣");
        assertThat(resolved.criteria().lengthCode()).isEqualTo("CROPPED");
        assertThat(resolved.criteria().sleeveCode()).isEqualTo("LONG_SLEEVE");

        assertThat(resolve("灰色运动短裤").criteria().predicates())
                .anyMatch(predicate -> predicate.attribute() == FashionQueryPredicate.Attribute.STYLE
                        && predicate.value().equals("ATHLEISURE")
                        && predicate.strength() == FashionQueryPredicate.Strength.SOFT);
    }

    @Test
    void recognizesThinOuterwearAsASoftThicknessPreference() {
        FashionResolvedSearch resolved = resolve("防晒浅色薄外套");

        assertThat(resolved.criteria().predicates()).anySatisfy(predicate -> {
            assertThat(predicate.attribute()).isEqualTo(FashionQueryPredicate.Attribute.THICKNESS);
            assertThat(predicate.value()).isEqualTo("LIGHT");
            assertThat(predicate.strength()).isEqualTo(FashionQueryPredicate.Strength.SOFT);
            assertThat(predicate.evidence()).isEqualTo("薄外套");
        });
    }

    @Test
    void exposesContradictoryHardPredicatesForClarification() {
        FashionResolvedSearch resolved = resolve("要长袖，不要长袖上衣");

        assertThat(resolved.requiresClarification()).isTrue();
        assertThat(resolved.conflicts()).singleElement().satisfies(conflict -> {
            assertThat(conflict.attribute()).isEqualTo(FashionQueryPredicate.Attribute.SLEEVE);
            assertThat(conflict.reason()).isEqualTo("SAME_VALUE_INCLUDED_AND_EXCLUDED");
        });
    }

    @Test
    void rejectsUnknownAndKnownOppositeFactsForHardIncludes() {
        WardrobeSearchCriteria criteria = resolve("不要纯色的白色短袖").criteria();

        assertThat(criteria.matches(garment("SHORT_SLEEVE", "CREW_NECK", "PULLOVER",
                "NOT_APPLICABLE", "PRINT"))).isTrue();
        assertThat(criteria.matches(garment("LONG_SLEEVE", "CREW_NECK", "PULLOVER",
                "NOT_APPLICABLE", "PRINT"))).isFalse();
        assertThat(criteria.matches(garment("UNKNOWN", "UNKNOWN", "UNKNOWN", "UNKNOWN", "PRINT"))).isFalse();
        assertThat(criteria.matches(garment("SHORT_SLEEVE", "CREW_NECK", "PULLOVER",
                "NOT_APPLICABLE", "SOLID"))).isFalse();
    }

    private static FashionResolvedSearch resolve(String keyword) {
        return FashionQueryIntentResolver.resolve(new FashionProductSearch(
                keyword, null, null, null, null, null, null, null, null, 5));
    }

    private static FashionReferenceGarment garment(String sleeve, String collar, String closure,
            String legShape, String pattern) {
        return new FashionReferenceGarment(1L, 1L, 1, "测试上衣", "TOP", "T_SHIRT", "UNISEX", "WHITE",
                List.of(), List.of(), List.of(), "REGULAR", pattern, "H_LINE", "REGULAR",
                sleeve, collar, closure, legShape, List.of("COTTON"), List.of("SUMMER"), List.of("DAILY"),
                1, "FULL", null, null, "{\"colorProfile\":{\"status\":\"ACCEPTED\",\"precision\":\"SHADE_VERIFIED\",\"secondaryCoverage\":\"CONFIRMED_EMPTY\"}}");
    }
}
