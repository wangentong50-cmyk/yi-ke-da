package com.example.ykdsummer.fashion.domain;

import com.example.ykdsummer.fashion.FashionReferenceFixtures;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.domain.FashionReferenceGarment;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Regression coverage for deterministic wardrobe filtering. */
class WardrobeSearchCriteriaTest {

    @Test
    void appliesTheSameGarmentFiltersToPublicReferenceLooks() {
        WardrobeSearchCriteria criteria = WardrobeSearchCriteria.from("T恤", "浅灰色", List.of("简约"),
                "宽松", null, List.of("夏季"), List.of("日常"), "棉");

        assertThat(criteria.matches(verifiedLook())).isTrue();
        assertThat(WardrobeSearchCriteria.from("外套", null, List.of(), null, null, List.of(), List.of(), null)
                .matches(verifiedLook())).isFalse();
    }

    @Test
    void requiresEverySuppliedConditionAndNormalizesChineseLabels() {
        WardrobeItem jeans = item(1L, "JEANS", "深蓝", List.of("白色"), List.of("简约", "通勤"), "宽松", "纯色",
                List.of("春季", "秋季"), List.of("通勤", "面试"), "牛仔");
        WardrobeSearchCriteria criteria = WardrobeSearchCriteria.from("牛仔裤", "深蓝", List.of("简约", "通勤"),
                "宽松", "纯色", List.of("春季", "秋季"), List.of("通勤", "面试"), "牛仔");

        assertThat(criteria.matches(jeans)).isTrue();
        assertThat(WardrobeSearchCriteria.from("牛仔裤", "黑色", List.of(), null, null, List.of(), List.of(), null)
                .matches(jeans)).isFalse();
        assertThat(WardrobeSearchCriteria.from("裤子", null, List.of(), null, null, List.of(), List.of(), null)
                .matches(jeans)).isTrue();
    }

    @Test
    void expandsCommonParentCategoriesWithoutMatchingUnrelatedItems() {
        WardrobeItem jacket = item(2L, "JACKET", "BLACK", List.of(), List.of(), "", "", List.of(), List.of(), "");
        WardrobeItem shirt = item(3L, "SHIRT", "WHITE", List.of(), List.of(), "", "", List.of(), List.of(), "");

        assertThat(WardrobeSearchCriteria.from("外套", null, List.of(), null, null, List.of(), List.of(), null)
                .matches(jacket)).isTrue();
        assertThat(WardrobeSearchCriteria.from("外套", null, List.of(), null, null, List.of(), List.of(), null)
                .matches(shirt)).isFalse();
    }

    @Test
    void keepsLongPantsAndShortsInSeparateQueryFamilies() {
        WardrobeItem jeans = item(4L, "JEANS", "BLUE", List.of(), List.of(), "", "", List.of(), List.of(), "");
        WardrobeItem casualPants = item(5L, "CASUAL_PANTS", "BLACK", List.of(), List.of(), "", "", List.of(), List.of(), "");
        WardrobeItem shorts = item(6L, "SHORTS", "BLACK", List.of(), List.of(), "", "", List.of(), List.of(), "");

        WardrobeSearchCriteria pants = WardrobeSearchCriteria.from("裤子", null, List.of(), null, null,
                List.of(), List.of(), null);
        WardrobeSearchCriteria shortsCriteria = WardrobeSearchCriteria.from("短裤", null, List.of(), null, null,
                List.of(), List.of(), null);
        WardrobeSearchCriteria bottoms = WardrobeSearchCriteria.from("下装", null, List.of(), null, null,
                List.of(), List.of(), null);

        assertThat(pants.matches(jeans)).isTrue();
        assertThat(pants.matches(casualPants)).isTrue();
        assertThat(pants.matches(shorts)).isFalse();
        assertThat(shortsCriteria.matches(shorts)).isTrue();
        assertThat(shortsCriteria.matches(jeans)).isFalse();
        assertThat(bottoms.matches(shorts)).isTrue();
    }

    @Test
    void appliesExplicitNegativeCategoryColorAndMaterialFilters() {
        WardrobeItem jeans = item(7L, "JEANS", "BLACK", List.of(), List.of(), "", "", List.of(), List.of(), "DENIM");
        WardrobeItem blackCasualPants = item(8L, "CASUAL_PANTS", "BLACK", List.of(), List.of(), "", "", List.of(), List.of(), "COTTON");
        WardrobeItem whiteCasualPants = item(9L, "CASUAL_PANTS", "WHITE", List.of(), List.of(), "", "", List.of(), List.of(), "COTTON");
        WardrobeSearchCriteria criteria = WardrobeSearchCriteria.from("下装", null, List.of(), null, null,
                List.of(), List.of(), null,
                List.of("牛仔裤"), List.of("黑色"), List.of("牛仔"));

        assertThat(criteria.matches(jeans)).isFalse();
        assertThat(criteria.matches(blackCasualPants)).isFalse();
        assertThat(criteria.matches(whiteCasualPants)).isTrue();
        assertThat(criteria.summary()).contains("排除类目", "排除颜色", "排除材质");
    }

    @Test
    void keepsSoftPreferencesOutOfTheHardCandidateGate() {
        FashionReferenceGarment garment = verifiedLook().garments().getFirst();
        WardrobeSearchCriteria criteria = FashionQueryIntentResolver.resolve(new FashionProductSearch(
                "简约宽松夏季日常上衣", "TOP", null, "复古", "冬季", "通勤", "修身",
                null, null, 5)).criteria();

        assertThat(criteria.matches(garment)).isFalse();
        assertThat(criteria.matchesHard(garment)).isTrue();
    }

    @Test
    void returnsPrecisePredicateReasonCodesAndRejectsUnknownHardFacts() {
        FashionReferenceGarment shortSleeve = new FashionReferenceGarment(
                1L, 1L, 1, "白色短袖", "TOP", "T_SHIRT", "UNISEX", "WHITE",
                List.of(), List.of(), List.of(), "REGULAR", "SOLID", "", "REGULAR",
                "SHORT_SLEEVE", "CREW_NECK", "PULLOVER", "NOT_APPLICABLE", List.of("COTTON"),
                List.of(), List.of(), 1, "FULL", null, null, "{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}");
        FashionReferenceGarment unknownSleeve = new FashionReferenceGarment(
                2L, 1L, 1, "白色上衣", "TOP", "T_SHIRT", "UNISEX", "WHITE",
                List.of(), List.of(), List.of(), "REGULAR", "SOLID", "", "REGULAR",
                "UNKNOWN", "UNKNOWN", "PULLOVER", "NOT_APPLICABLE", List.of("COTTON"),
                List.of(), List.of(), 1, "FULL", null, null, "{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}");
        WardrobeSearchCriteria longSleeve = FashionQueryIntentResolver.resolve(new FashionProductSearch(
                "白色长袖上衣", "TOP", null, null, null, null, null, null, 5)).criteria();

        assertThat(longSleeve.matchesHard(shortSleeve)).isFalse();
        assertThat(longSleeve.hardMismatchReason(shortSleeve)).isEqualTo("SLEEVE_MISMATCH");
        assertThat(longSleeve.matchesHard(unknownSleeve)).isFalse();
        assertThat(longSleeve.hardMismatchReason(unknownSleeve)).isEqualTo("SLEEVE_MISMATCH");
    }

    @Test
    void standardizesReasonCodesAcrossEveryCoreHardAttribute() {
        FashionReferenceGarment garment = new FashionReferenceGarment(
                3L, 1L, 1, "白色纯色短袖", "TOP", "T_SHIRT", "UNISEX", "WHITE",
                List.of(), List.of(), List.of(), "REGULAR", "SOLID", "", "REGULAR",
                "SHORT_SLEEVE", "CREW_NECK", "PULLOVER", "NOT_APPLICABLE", List.of("COTTON"),
                List.of(), List.of(), 1, "FULL", null, null, "{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}");
        Map<FashionQueryPredicate, String> cases = new LinkedHashMap<>();
        cases.put(predicate(FashionQueryPredicate.Attribute.CATEGORY,
                FashionQueryPredicate.Polarity.INCLUDE, "BOTTOM"), "CATEGORY_MISMATCH");
        cases.put(predicate(FashionQueryPredicate.Attribute.COLOR,
                FashionQueryPredicate.Polarity.INCLUDE, "BLACK"), "COLOR_MISMATCH");
        cases.put(predicate(FashionQueryPredicate.Attribute.PATTERN,
                FashionQueryPredicate.Polarity.EXCLUDE, "SOLID"), "EXCLUDED_PATTERN");
        cases.put(predicate(FashionQueryPredicate.Attribute.LENGTH,
                FashionQueryPredicate.Polarity.INCLUDE, "CROPPED"), "LENGTH_MISMATCH");
        cases.put(predicate(FashionQueryPredicate.Attribute.MATERIAL,
                FashionQueryPredicate.Polarity.EXCLUDE, "COTTON"), "EXCLUDED_MATERIAL");
        cases.put(predicate(FashionQueryPredicate.Attribute.SLEEVE,
                FashionQueryPredicate.Polarity.INCLUDE, "LONG_SLEEVE"), "SLEEVE_MISMATCH");
        cases.put(predicate(FashionQueryPredicate.Attribute.COLLAR,
                FashionQueryPredicate.Polarity.EXCLUDE, "CREW_NECK"), "EXCLUDED_COLLAR");
        cases.put(predicate(FashionQueryPredicate.Attribute.CLOSURE,
                FashionQueryPredicate.Polarity.INCLUDE, "ZIPPER"), "CLOSURE_MISMATCH");
        cases.put(predicate(FashionQueryPredicate.Attribute.LEG_SHAPE,
                FashionQueryPredicate.Polarity.INCLUDE, "STRAIGHT"), "LEG_SHAPE_MISMATCH");

        cases.forEach((predicate, reason) -> {
            WardrobeSearchCriteria criteria = new WardrobeSearchCriteria(
                    Set.of(), "", Set.of(), "", "", Set.of(), Set.of(), "", "", "",
                    Set.of(), Set.of(), Set.of(), List.of(predicate));
            assertThat(criteria.matchesHard(garment)).as(predicate.summary()).isFalse();
            assertThat(criteria.hardMismatchReason(garment)).as(predicate.summary()).isEqualTo(reason);
        });
    }

    @Test
    void recognizesBlackWhiteAsACompoundColorFamilyWhenEvaluatingPredicates() {
        FashionReferenceGarment garment = new FashionReferenceGarment(
                4L, 1L, 1, "黑白条纹衬衫", "TOP", "SHIRT", "UNISEX", "BLACK",
                List.of("WHITE"), List.of(), List.of(), "REGULAR", "STRIPED", "", "REGULAR",
                "SHORT_SLEEVE", "SHIRT_COLLAR", "BUTTON", "NOT_APPLICABLE", List.of("COTTON"),
                List.of("SUMMER"), List.of("DAILY"), 1, "FULL", null, null, "{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}");
        WardrobeSearchCriteria criteria = new WardrobeSearchCriteria(
                Set.of("SHIRT"), "", Set.of(), "", "STRIPED", Set.of(), Set.of(), "", "", "",
                Set.of(), Set.of(), Set.of(), List.of(predicate(FashionQueryPredicate.Attribute.COLOR,
                        FashionQueryPredicate.Polarity.INCLUDE, "BLACK_WHITE")));

        assertThat(criteria.matchesHard(garment)).isTrue();

        FashionReferenceGarment whiteOnly = new FashionReferenceGarment(
                5L, 1L, 1, "白色格纹衬衫", "TOP", "SHIRT", "UNISEX", "WHITE",
                List.of(), List.of(), List.of(), "REGULAR", "CHECKED", "", "REGULAR",
                "SHORT_SLEEVE", "SHIRT_COLLAR", "BUTTON", "NOT_APPLICABLE", List.of("COTTON"),
                List.of(), List.of(), 1, "FULL", null, null, "{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}");
        assertThat(criteria.matchesHard(whiteOnly)).isFalse();

        WardrobeSearchCriteria blueWhite = new WardrobeSearchCriteria(
                Set.of("SHIRT"), "", Set.of(), "", "CHECKED", Set.of(), Set.of(), "", "", "",
                Set.of(), Set.of(), Set.of(), List.of(predicate(FashionQueryPredicate.Attribute.COLOR,
                        FashionQueryPredicate.Polarity.INCLUDE, "BLUE_WHITE")));
        assertThat(blueWhite.matchesHard(whiteOnly)).isFalse();
    }

    private static FashionQueryPredicate predicate(FashionQueryPredicate.Attribute attribute,
            FashionQueryPredicate.Polarity polarity, String value) {
        return new FashionQueryPredicate(attribute, polarity, value,
                FashionQueryPredicate.Strength.HARD, "test");
    }

    private static WardrobeItem item(long id, String category, String color, List<String> secondaryColors, List<String> styles,
                                     String fit, String pattern, List<String> seasons, List<String> occasions, String material) {
        Instant now = Instant.now();
        return new WardrobeItem(id, 1L, "instance", "", "", category, color, secondaryColors, styles, fit, pattern, seasons,
                occasions, material, "ACTIVE", "SUCCEEDED", 1, null, "USER_CONFIRMED", "", "1.0.0", "{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}", now, now);
    }
    private static FashionReferenceLook verifiedLook(){
        try{
            var mapper=new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
            var tree=mapper.valueToTree(FashionReferenceFixtures.look());
            for(var g:tree.path("garments"))((com.fasterxml.jackson.databind.node.ObjectNode)g).put("attributesJson","{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}");
            return mapper.treeToValue(tree,FashionReferenceLook.class);
        }catch(Exception e){throw new IllegalStateException(e);}
    }
}
