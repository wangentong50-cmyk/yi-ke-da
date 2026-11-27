package com.example.ykdsummer.fashion.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Regression coverage for deterministic query-category resolution. */
class FashionQueryIntentResolverTest {

    @Test
    void resolvesExactJeansAndColorEvenWhenTheToolOnlyProvidesBottom() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("蓝色牛仔裤", "BOTTOM", "BLUE", null, null, null, null, null, 5));

        assertThat(resolved.criteria().categoryCodes()).containsExactly("JEANS");
        assertThat(resolved.criteria().color()).isEqualTo("BLUE");
        assertThat(resolved.criteria().material()).isEqualTo("DENIM");
        assertThat(resolved.broadCategory()).isFalse();
        assertThat(resolved.primaryColorOnly()).isTrue();
    }

    @Test
    void defaultsGenericPantsToLongPantsAndKeepsShortsExplicit() {
        FashionResolvedSearch broad = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("裤子", "BOTTOM", null, null, null, null, null, null, 5));
        FashionResolvedSearch longPants = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("长裤", "BOTTOM", null, null, null, null, null, null, 5));
        FashionResolvedSearch shorts = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("短裤", "BOTTOM", null, null, null, null, null, null, 5));

        assertThat(broad.criteria().categoryCodes()).contains("JEANS", "CASUAL_PANTS");
        assertThat(broad.criteria().categoryCodes()).doesNotContain("SHORTS", "DENIM_SHORTS");
        assertThat(broad.broadCategory()).isTrue();
        assertThat(longPants.criteria().categoryCodes()).contains("JEANS", "CASUAL_PANTS");
        assertThat(longPants.criteria().categoryCodes()).doesNotContain("SHORTS", "DENIM_SHORTS");
        assertThat(longPants.broadCategory()).isFalse();
        assertThat(shorts.criteria().categoryCodes()).containsExactlyInAnyOrder("SHORTS", "DENIM_SHORTS");
        assertThat(shorts.criteria().categoryCodes()).doesNotContain("JEANS", "CASUAL_PANTS");
    }

    @Test
    void resolvesKnitVestAsExactVestInsteadOfAParentTop() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("白色针织背心", "TOP", "WHITE", null, null, null, null, null, 5));

        assertThat(resolved.criteria().categoryCodes()).containsExactly("VEST");
        assertThat(resolved.criteria().color()).isEqualTo("WHITE");
        assertThat(resolved.criteria().material()).isEqualTo("KNIT");
        assertThat(resolved.broadCategory()).isFalse();
    }

    @Test
    void givesSpecificShirtAndDenimJacketPhrasesPriorityOverGenericTokens() {
        FashionResolvedSearch shirt = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("卡其色短袖衬衫", "TOP",
                        null, null, null, null, null, null, 5));
        FashionResolvedSearch denimJacket = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("深蓝色牛仔夹克", "OUTERWEAR",
                        null, null, null, null, null, null, 5));

        assertThat(shirt.criteria().categoryCodes()).containsExactly("SHIRT");
        assertThat(shirt.criteria().sleeveCode()).isEqualTo("SHORT_SLEEVE");
        assertThat(denimJacket.criteria().categoryCodes()).containsExactly("DENIM_JACKET");
        assertThat(denimJacket.criteria().material()).isEqualTo("DENIM");

        FashionResolvedSearch synonym = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("米白短袖衬衣", "TOP",
                        null, null, null, null, null, null, 5));
        assertThat(synonym.criteria().categoryCodes()).containsExactly("SHIRT");
    }

    @Test
    void resolvesKnitTopToTheDatasetSubcategoryAndAcceptsItsStoredMaterialCode() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("米白色针织上衣", "TOP", null, null, null, null, null, null, 5));

        assertThat(resolved.criteria().categoryCodes()).containsExactly("KNIT_TOP");
        assertThat(resolved.criteria().material()).isEqualTo("KNIT");
        assertThat(resolved.criteria().matches(new FashionReferenceGarment(
                1L, 1L, 1, "米白色针织上衣", "TOP", "KNIT_TOP", "UNISEX", "OFF_WHITE",
                List.of(), List.of(), List.of("CASUAL"), "REGULAR", "TEXTURED", "H_LINE", "REGULAR",
                List.of("KNIT_UNSPECIFIED"), List.of("SUMMER"), List.of("DAILY"), 1, "FULL",
                null, null, "{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}"))).isTrue();
    }

    @Test
    void resolvesStraightPantsThroughTheStoredSilhouetteField() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("直筒裤", "BOTTOM", null, null, null, null, null, null, 5));

        assertThat(resolved.criteria().categoryCodes()).contains("CASUAL_PANTS");
        assertThat(resolved.criteria().categoryCodes()).doesNotContain("SHORTS", "DENIM_SHORTS");
        assertThat(resolved.criteria().legShapeCode()).isEqualTo("STRAIGHT");
        assertThat(resolved.criteria().silhouetteCode()).isBlank();
        assertThat(resolved.criteria().fitCode()).isBlank();
    }

    @Test
    void treatsLongPantsAsABottomFamilyWithoutApplyingTopLength() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("灰色长款裤子", "BOTTOM", null, null, null, null, null, null, 5));

        assertThat(resolved.criteria().categoryCodes()).contains("JEANS", "CASUAL_PANTS");
        assertThat(resolved.criteria().lengthCode()).isBlank();
        assertThat(resolved.criteria().predicates())
                .noneMatch(predicate -> predicate.attribute() == FashionQueryPredicate.Attribute.LENGTH
                        && predicate.value().equals("LONG"));
    }

    @Test
    void promotesPatternAndColorToneIntoHardCriteria() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("深色格纹衬衫", "TOP", "DARK", null, null, null, null, null, 5));

        assertThat(resolved.criteria().categoryCodes()).containsExactly("SHIRT");
        assertThat(resolved.criteria().color()).isEqualTo("DARK");
        assertThat(resolved.criteria().patternCode()).isEqualTo("CHECKED");
        assertThat(resolved.criteria().matches(new FashionReferenceGarment(
                1L, 1L, 1, "藏青格纹衬衫", "TOP", "SHIRT", "UNISEX", "NAVY",
                List.of(), List.of(), List.of("CASUAL"), "REGULAR", "PLAID", "H_LINE", "REGULAR",
                List.of("COTTON"), List.of("SUMMER"), List.of("DAILY"), 1, "FULL",
                null, null, "{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}"))).isTrue();
        assertThat(resolved.criteria().matches(new FashionReferenceGarment(
                2L, 1L, 2, "浅灰纯色衬衫", "TOP", "SHIRT", "UNISEX", "LIGHT_GRAY",
                List.of(), List.of(), List.of("CASUAL"), "REGULAR", "SOLID", "H_LINE", "REGULAR",
                List.of("COTTON"), List.of("SUMMER"), List.of("DAILY"), 1, "FULL",
                null, null, "{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}"))).isFalse();
    }

    @Test
    void resolvesPurpleColorForCorrectedReferenceFacts() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("浅紫色衬衫", "TOP", "LIGHT_PURPLE", null, null, null, null, null, 5));

        assertThat(resolved.criteria().categoryCodes()).containsExactly("SHIRT");
        assertThat(resolved.criteria().color()).isEqualTo("LIGHT_PURPLE");
        assertThat(resolved.criteria().matches(garment("TOP", "SHIRT", "LIGHT_PURPLE", List.of(),
                "REGULAR", "H_LINE", "REGULAR"))).isTrue();
    }

    @Test
    void treatsBlueWhiteAsACompoundHardColorConstraint() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("蓝白配色的格纹衬衫", "TOP", "BLUE_WHITE", null, null, null, null, null, 5));

        assertThat(resolved.criteria().color()).isEqualTo("BLUE_WHITE");
        assertThat(resolved.criteria().predicates()).anySatisfy(predicate -> {
            assertThat(predicate.attribute()).isEqualTo(FashionQueryPredicate.Attribute.COLOR);
            assertThat(predicate.value()).isEqualTo("BLUE_WHITE");
            assertThat(predicate.strength()).isEqualTo(FashionQueryPredicate.Strength.HARD);
        });
    }

    @Test
    void doesNotTurnNegatedTermsIntoPositiveConstraints() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("不要短裤的下装", "BOTTOM", null, null, null, null, null, null, 5));
        FashionResolvedSearch denimExcluded = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("不想要牛仔的裤子", "PANTS", null, null, null, null, null, null, 5));

        assertThat(resolved.criteria().categoryCodes()).contains("BOTTOM");
        assertThat(resolved.criteria().categoryCodes()).contains("SHORTS");
        assertThat(denimExcluded.criteria().material()).isBlank();
        assertThat(resolved.criteria().excludedCategoryCodes()).contains("SHORTS", "DENIM_SHORTS");
        assertThat(denimExcluded.criteria().excludedMaterials()).contains("DENIM");
    }

    @Test
    void excludesAllLongPantsOnlyWhenLongPantsAreExplicitlyNegated() {
        FashionResolvedSearch noLongPants = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("不要长裤的夏季下装", "BOTTOM",
                        null, null, null, null, null, null, 5));

        assertThat(noLongPants.criteria().excludedCategoryCodes()).contains(
                "JEANS", "CASUAL_PANTS", "CARGO_PANTS", "TROUSERS", "SWEATPANTS");
        assertThat(noLongPants.criteria().matches(garment("BOTTOM", "TROUSERS", "LIGHT_GRAY",
                List.of("SYNTHETIC_BLEND"), "OVERSIZED", "WIDE_LEG", "FULL_LENGTH"))).isFalse();
        assertThat(noLongPants.criteria().matches(garment("BOTTOM", "SHORTS", "BLACK",
                List.of("SYNTHETIC_BLEND"), "RELAXED", "STRAIGHT", "SHORTS_LENGTH"))).isTrue();

        FashionResolvedSearch noDenimLongPants = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("不想要牛仔的长裤", "BOTTOM",
                        null, null, null, null, null, null, 5));
        assertThat(noDenimLongPants.criteria().excludedCategoryCodes())
                .doesNotContain("CASUAL_PANTS", "TROUSERS", "CARGO_PANTS");
        assertThat(noDenimLongPants.criteria().matches(garment("BOTTOM", "CASUAL_PANTS", "BLACK",
                List.of("COTTON"), "REGULAR", "STRAIGHT", "FULL_LENGTH"))).isTrue();
    }

    @Test
    void parsesDirectNegativeTermsBeforeSemanticRetrieval() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("不要牛仔的蓝色裤子", "BOTTOM", "BLUE", null, null, null, null, null, 5));

        assertThat(resolved.criteria().color()).isEqualTo("BLUE");
        assertThat(resolved.criteria().material()).isBlank();
        assertThat(resolved.criteria().excludedMaterials()).contains("DENIM");
        assertThat(resolved.criteria().excludedCategoryCodes()).contains("JEANS", "DENIM_SHORTS");
        assertThat(resolved.criteria().matches(garment("BOTTOM", "JEANS", "BLUE", List.of("DENIM"),
                "REGULAR", "STRAIGHT", "FULL_LENGTH"))).isFalse();
        assertThat(resolved.criteria().matches(garment("BOTTOM", "CASUAL_PANTS", "BLUE", List.of("COTTON"),
                "REGULAR", "STRAIGHT", "FULL_LENGTH"))).isTrue();

        FashionResolvedSearch specific = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("不要牛仔裤的蓝色裤子", "BOTTOM", null, null, null, null, null, null, 5));
        assertThat(specific.criteria().excludedCategoryCodes()).contains("JEANS", "DENIM_SHORTS");
        assertThat(specific.criteria().excludedMaterials()).contains("DENIM");
        assertThat(specific.criteria().matches(garment("BOTTOM", "SHORTS", "BLUE", List.of("COTTON_DENIM"),
                "RELAXED", "WIDE_LEG", "SHORTS_LENGTH"))).isFalse();

        FashionResolvedSearch positive = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("蓝色牛仔裤", "BOTTOM", null, null, null, null, null, null, 5));
        assertThat(positive.criteria().matches(garment("BOTTOM", "JEANS", "BLUE", List.of("COTTON_DENIM"),
                "REGULAR", "STRAIGHT", "FULL_LENGTH"))).isTrue();
    }

    @Test
    void recognizesNegationWithFillerWordsBeforeMaterial() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("蓝色长裤，不要任何牛仔面料", "BOTTOM",
                        null, null, null, null, null, null, 5));

        assertThat(resolved.criteria().material()).isBlank();
        assertThat(resolved.criteria().excludedMaterials()).contains("DENIM");
        assertThat(resolved.criteria().matches(garment("BOTTOM", "JEANS", "BLUE", List.of("DENIM"),
                "RELAXED", "WIDE_LEG", "FULL_LENGTH"))).isFalse();
        assertThat(resolved.criteria().matches(garment("BOTTOM", "CASUAL_PANTS", "BLUE", List.of("COTTON"),
                "REGULAR", "STRAIGHT", "FULL_LENGTH"))).isTrue();
    }

    @Test
    void treatsNegatedRelaxedFitAsAHardExclusionForRelaxedAndOversizedItems() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("不要宽松的黑色长裤", "BOTTOM",
                        null, null, null, null, null, null, 5));

        assertThat(resolved.criteria().predicates()).anySatisfy(predicate -> {
            assertThat(predicate.attribute()).isEqualTo(FashionQueryPredicate.Attribute.FIT);
            assertThat(predicate.polarity()).isEqualTo(FashionQueryPredicate.Polarity.EXCLUDE);
            assertThat(predicate.value()).isEqualTo("RELAXED");
            assertThat(predicate.strength()).isEqualTo(FashionQueryPredicate.Strength.HARD);
        });
        assertThat(resolved.criteria().matches(garment("BOTTOM", "JEANS", "BLACK", List.of("DENIM"),
                "RELAXED", "STRAIGHT", "FULL_LENGTH"))).isFalse();
        assertThat(resolved.criteria().matches(garment("BOTTOM", "JEANS", "BLACK", List.of("DENIM"),
                "OVERSIZED", "STRAIGHT", "FULL_LENGTH"))).isFalse();
        assertThat(resolved.criteria().matches(garment("BOTTOM", "JEANS", "BLACK", List.of("DENIM"),
                "REGULAR", "STRAIGHT", "FULL_LENGTH"))).isTrue();
    }

    @Test
    void treatsGenericJacketAsAParentFamilyButKeepsDenimJacketSpecific() {
        FashionResolvedSearch generic = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("蓝色夹克", "OUTERWEAR",
                        null, null, null, null, null, null, 5));
        FashionResolvedSearch denim = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("蓝色牛仔夹克", "OUTERWEAR",
                        null, null, null, null, null, null, 5));

        assertThat(generic.criteria().categoryCodes()).containsExactlyInAnyOrder("JACKET", "DENIM_JACKET");
        assertThat(generic.criteria().matches(garment("OUTERWEAR", "DENIM_JACKET", "BLUE", List.of("DENIM"),
                "REGULAR", "STRUCTURED", "REGULAR"))).isTrue();
        assertThat(denim.criteria().categoryCodes()).containsExactly("DENIM_JACKET");
    }

    @Test
    void keepsHoodieAndSweatshirtBoundariesOutOfGenericTops() {
        FashionResolvedSearch hoodie = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("黑色连帽卫衣", "TOP", null, null, null, null, null, null, 5));
        FashionResolvedSearch sweatshirt = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("白色无帽卫衣", "TOP", null, null, null, null, null, null, 5));
        FashionResolvedSearch family = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("白色卫衣", "TOP", null, null, null, null, null, null, 5));

        assertThat(hoodie.criteria().categoryCodes()).containsExactly("HOODIE");
        assertThat(sweatshirt.criteria().categoryCodes()).containsExactly("SWEATSHIRT");
        assertThat(family.criteria().categoryCodes()).containsExactlyInAnyOrder("HOODIE", "SWEATSHIRT");
        assertThat(hoodie.criteria().matches(garmentWithConstruction("TOP", "HOODIE", "BLACK", List.of(),
                "REGULAR", "H_LINE", "REGULAR", "LONG_SLEEVE", "HOODED", "PULLOVER",
                "NOT_APPLICABLE"))).isTrue();
        assertThat(hoodie.criteria().matches(garment("TOP", "T_SHIRT", "BLACK", List.of(),
                "REGULAR", "H_LINE", "REGULAR"))).isFalse();

        FashionResolvedSearch interposedColor = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("无帽黑色卫衣", "TOP", null, null, null, null, null, null, 5));
        assertThat(interposedColor.criteria().categoryCodes()).containsExactly("SWEATSHIRT");
        assertThat(interposedColor.criteria().matches(garment("TOP", "HOODIE", "BLACK", List.of(),
                "REGULAR", "H_LINE", "REGULAR"))).isFalse();
    }

    @Test
    void resolvesCompoundLongPantsAndWideLegPhrasesWithoutLeakingShorts() {
        FashionResolvedSearch wide = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("黑色宽腿裤", "BOTTOM", null, null, null, null, null, null, 5));
        FashionResolvedSearch cargo = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("卡其色工装长裤", "BOTTOM", null, null, null, null, null, null, 5));
        FashionResolvedSearch casual = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("直筒休闲长裤", "BOTTOM", null, null, null, null, null, null, 5));

        assertThat(wide.criteria().categoryCodes()).doesNotContain("SHORTS", "DENIM_SHORTS");
        assertThat(wide.criteria().legShapeCode()).isEqualTo("WIDE_LEG");
        assertThat(cargo.criteria().categoryCodes()).containsExactly("CARGO_PANTS");
        assertThat(cargo.criteria().styleTags()).containsExactly("WORKWEAR");
        assertThat(casual.criteria().categoryCodes()).containsExactly("CASUAL_PANTS");
        assertThat(casual.criteria().legShapeCode()).isEqualTo("STRAIGHT");
    }

    @Test
    void resolvesSweatpantsAndSpecificOuterwearInsteadOfBroadFamilies() {
        FashionResolvedSearch graySweatpants = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("灰色卫裤", "BOTTOM", null, null, null, null, null, null, 5));
        FashionResolvedSearch trench = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("米色风衣", "OUTERWEAR", null, null, null, null, null, null, 5));
        FashionResolvedSearch windbreaker = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("深色防风夹克", "OUTERWEAR", null, null, null, null, null, null, 5));

        assertThat(graySweatpants.criteria().categoryCodes()).containsExactly("SWEATPANTS");
        assertThat(graySweatpants.criteria().matches(garment("BOTTOM", "SHORTS", "GRAY",
                List.of("COTTON"), "REGULAR", "STRAIGHT", "SHORTS_LENGTH"))).isFalse();
        assertThat(trench.criteria().categoryCodes()).containsExactly("TRENCH_COAT");
        assertThat(windbreaker.criteria().categoryCodes()).containsExactly("WINDBREAKER");
    }

    @Test
    void excludesNaturalCargoPhraseAndKeepsExplicitGrayOutOfBlueGray() {
        FashionResolvedSearch noCargo = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("不要工装的灰色长裤", "BOTTOM",
                        "GRAY", null, null, null, null, null, 5));
        FashionResolvedSearch gray = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("灰色长袖衬衫", "TOP",
                        "GRAY", null, null, null, null, null, 5));

        assertThat(noCargo.criteria().excludedCategoryCodes()).contains("CARGO_PANTS");
        assertThat(noCargo.criteria().matches(garment("BOTTOM", "CARGO_PANTS", "GRAY",
                List.of("COTTON"), "REGULAR", "STRAIGHT", "FULL_LENGTH"))).isFalse();
        assertThat(gray.criteria().matches(garmentWithConstruction("TOP", "SHIRT", "BLUE_GRAY",
                List.of("COTTON"), "REGULAR", "H_LINE", "REGULAR", "LONG_SLEEVE",
                "SHIRT_COLLAR", "BUTTON", "NOT_APPLICABLE"))).isFalse();
        assertThat(gray.criteria().matches(garmentWithConstruction("TOP", "SHIRT", "GRAY",
                List.of("COTTON"), "REGULAR", "H_LINE", "REGULAR", "LONG_SLEEVE",
                "SHIRT_COLLAR", "BUTTON", "NOT_APPLICABLE"))).isTrue();
    }

    @Test
    void extractsSummerAndLightweightSignalsWithoutWideningOuterwearCategory() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("夏天薄款外套", "OUTERWEAR", null, null, null, null, null, null, 5));

        assertThat(resolved.criteria().categoryCodes()).contains("OUTERWEAR", "JACKET", "DENIM_JACKET",
                "LEATHER_JACKET", "BLAZER", "TRENCH_COAT", "COAT", "DOWN_JACKET", "PUFFER_JACKET",
                "CARDIGAN", "WINDBREAKER", "OTHER_OUTERWEAR", "UNKNOWN_OUTERWEAR");
        assertThat(resolved.criteria().styleTags()).contains("LIGHTWEIGHT");
        assertThat(resolved.criteria().predicates()).anySatisfy(predicate -> {
            assertThat(predicate.attribute()).isEqualTo(FashionQueryPredicate.Attribute.THICKNESS);
            assertThat(predicate.value()).isEqualTo("LIGHT");
            assertThat(predicate.strength()).isEqualTo(FashionQueryPredicate.Strength.SOFT);
        });
    }

    @Test
    void resolvesBreathabilityAsASeparateSoftPreference() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("透气的夏季外套", "OUTERWEAR", null, null, null, null, null, null, 5));

        assertThat(resolved.criteria().predicates()).anySatisfy(predicate -> {
            assertThat(predicate.attribute()).isEqualTo(FashionQueryPredicate.Attribute.BREATHABILITY);
            assertThat(predicate.value()).isEqualTo("HIGH");
            assertThat(predicate.strength()).isEqualTo(FashionQueryPredicate.Strength.SOFT);
        });
    }

    @Test
    void resolvesDatasetColorCompoundsAndCargoShortsStyle() {
        FashionResolvedSearch darkBrown = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("深棕色短袖上衣", "TOP", "DARK_BROWN", null, null, null, null, null, 5));
        FashionResolvedSearch brownGray = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("棕灰色格纹衬衫", "TOP", "BROWN", null, null, null, null, null, 5));
        FashionResolvedSearch beigeGray = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("米灰色休闲裤", "BOTTOM", "BEIGE", null, null, null, null, null, 5));
        FashionResolvedSearch cargoShorts = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("黑色工装短裤", "BOTTOM", "BLACK", null, null, null, null, null, 5));

        assertThat(darkBrown.criteria().color()).isEqualTo("DARK_BROWN");
        assertThat(brownGray.criteria().color()).isEqualTo("BROWN");
        assertThat(beigeGray.criteria().color()).isEqualTo("BEIGE");
        assertThat(cargoShorts.criteria().categoryCodes()).containsExactlyInAnyOrder("SHORTS", "DENIM_SHORTS");
        assertThat(cargoShorts.criteria().styleTags()).containsExactly("WORKWEAR");
        assertThat(cargoShorts.criteria().matches(garment("BOTTOM", "DENIM_SHORTS", "BLACK",
                List.of("DENIM"), "REGULAR", "STRAIGHT", "SHORTS_LENGTH"))).isFalse();
        assertThat(cargoShorts.criteria().matches(new FashionReferenceGarment(
                1L, 1L, 1, "黑色宽松工装短裤", "BOTTOM", "SHORTS", "UNISEX", "BLACK",
                List.of(), List.of(), List.of("WORKWEAR"), "RELAXED", "SOLID", "STRAIGHT",
                "SHORTS_LENGTH", List.of("SYNTHETIC_BLEND"), List.of("SUMMER"), List.of("DAILY"),
                1, "FULL", null, null, "{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}"))).isTrue();
    }

    @Test
    void recognizesTaperedAndLengthConstraints() {
        FashionResolvedSearch tapered = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("灰色窄脚裤", "BOTTOM", null, null, null, null, null, null, 5));
        FashionResolvedSearch cropped = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("短款黑色外套", "OUTERWEAR", null, null, null, null, null, null, 5));

        assertThat(tapered.criteria().legShapeCode()).isEqualTo("TAPERED");
        assertThat(tapered.criteria().categoryCodes()).doesNotContain("SHORTS", "DENIM_SHORTS");
        assertThat(cropped.criteria().lengthCode()).isEqualTo("CROPPED");
    }

    @Test
    void enforcesTheTenSentencePantsLengthBoundary() {
        List<String> longPantsQueries = List.of(
                "蓝色裤子", "帮我找条裤子", "宽松裤", "不要牛仔裤的蓝色裤子", "不想要牛仔的长裤");
        for (String query : longPantsQueries) {
            FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                    new FashionProductSearch(query, "BOTTOM", null, null, null, null, null, null, 5));
            assertThat(resolved.criteria().categoryCodes()).as(query)
                    .doesNotContain("SHORTS", "DENIM_SHORTS");
        }

        FashionResolvedSearch shorts = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("蓝色短裤", "BOTTOM", null, null, null, null, null, null, 5));
        assertThat(shorts.criteria().categoryCodes()).contains("SHORTS");
        assertThat(shorts.criteria().lengthCode()).isBlank();

        FashionResolvedSearch denimExcludedShorts = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("不要牛仔的蓝色短裤", "BOTTOM", null, null, null, null, null, null, 5));
        assertThat(denimExcludedShorts.criteria().categoryCodes()).contains("SHORTS");
        assertThat(denimExcludedShorts.criteria().excludedMaterials()).contains("DENIM");

        FashionResolvedSearch fiveQuarter = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("蓝色五分裤", "BOTTOM", null, null, null, null, null, null, 5));
        assertThat(fiveQuarter.criteria().categoryCodes()).contains("SHORTS");
        assertThat(fiveQuarter.criteria().lengthCode()).isEqualTo("SHORTS_LENGTH");

        for (String query : List.of("蓝色七分裤", "蓝色九分裤")) {
            FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                    new FashionProductSearch(query, "BOTTOM", null, null, null, null, null, null, 5));
            assertThat(resolved.criteria().categoryCodes()).as(query)
                    .doesNotContain("SHORTS", "DENIM_SHORTS");
            assertThat(resolved.criteria().lengthCode()).as(query).isEqualTo("CROPPED_PANTS");
        }

        FashionResolvedSearch first = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("不要牛仔的蓝色裤子", "BOTTOM", null, null, null, null, null, null, 5));
        for (int i = 0; i < 10; i++) {
            FashionResolvedSearch repeated = FashionQueryIntentResolver.resolve(
                    new FashionProductSearch("不要牛仔的蓝色裤子", "BOTTOM", null, null, null, null, null, null, 5));
            assertThat(repeated.criteria()).isEqualTo(first.criteria());
        }
    }

    @Test
    void parsesNegatedSiblingCategoriesWithoutWideningThePositiveCategory() {
        FashionResolvedSearch noPolo = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("不要Polo的黑色短袖上衣", "TOP", null, null, null, null, null, null, 5));
        FashionResolvedSearch noJacket = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("不要夹克的黑色上衣", "TOP", null, null, null, null, null, null, 5));

        assertThat(noPolo.criteria().categoryCodes()).containsExactly("T_SHIRT");
        assertThat(noPolo.criteria().excludedCategoryCodes()).containsExactly("POLO");
        assertThat(noJacket.criteria().categoryCodes()).contains("TOP");
        assertThat(noJacket.criteria().excludedCategoryCodes()).contains("JACKET");
        assertThat(noPolo.criteria().matches(garment("TOP", "POLO", "BLACK", List.of(),
                "REGULAR", "H_LINE", "REGULAR"))).isFalse();
        assertThat(noPolo.criteria().matches(garmentWithConstruction("TOP", "T_SHIRT", "BLACK", List.of(),
                "REGULAR", "H_LINE", "REGULAR", "SHORT_SLEEVE", "CREW_NECK", "PULLOVER",
                "NOT_APPLICABLE"))).isTrue();
    }

    @Test
    void recordsSourceAndSeparatesHardConstraintsFromRelaxablePreferences() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("黑色宽松裤子", "PANTS", "BLACK", "休闲", "夏季", "日常", null,
                        null, null, 5), FashionSearchScope.EXTERNAL_CANDIDATE);

        assertThat(resolved.sourceScope()).isEqualTo(FashionSearchScope.EXTERNAL_CANDIDATE);
        assertThat(resolved.hardConstraints()).contains("SOURCE_SCOPE", "CATEGORY", "COLOR");
        assertThat(resolved.hardConstraints()).doesNotContain("STYLE", "FIT", "SILHOUETTE");
        assertThat(resolved.relaxableConstraints()).contains("COLOR_TONE", "STYLE", "SEASON", "OCCASION");
        assertThat(resolved.hasHardConstraint("material")).isFalse();
        assertThat(resolved.canRelax("category")).isFalse();
    }

    @Test
    void coordinatedNegativeFitsDoNotCreateAPositiveOversizedPreference() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("黑色裤子，排除宽松和超宽松", "BOTTOM",
                        null, null, null, null, null, null, 5));

        assertThat(resolved.criteria().fitCode()).isBlank();
        assertThat(resolved.criteria().predicates()).noneMatch(predicate ->
                predicate.attribute() == FashionQueryPredicate.Attribute.FIT
                        && predicate.polarity() == FashionQueryPredicate.Polarity.INCLUDE);
        assertThat(resolved.criteria().predicates()).anyMatch(predicate ->
                predicate.attribute() == FashionQueryPredicate.Attribute.FIT
                        && predicate.polarity() == FashionQueryPredicate.Polarity.EXCLUDE
                        && predicate.value().equals("RELAXED"));
    }

    @Test
    void relaxesOnlyApprovedColorAndFitDimensions() {
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch("黑色宽松窄脚裤", "PANTS", null, null, null, null, null, null, 5));

        WardrobeSearchCriteria relaxed = FashionQueryIntentResolver.relaxedCriteria(
                resolved.criteria(), java.util.Set.of(FashionSearchRelaxations.COLOR_TONE,
                        FashionSearchRelaxations.FIT));

        assertThat(relaxed.color()).isBlank();
        assertThat(relaxed.fitCode()).isBlank();
        assertThat(relaxed.silhouetteCode()).isBlank();
        assertThat(relaxed.categoryCodes()).isEqualTo(resolved.criteria().categoryCodes());
        assertThat(relaxed.excludedCategoryCodes()).isEqualTo(resolved.criteria().excludedCategoryCodes());
    }

    private static FashionReferenceGarment garment(String category, String subCategory, String color,
            List<String> materials, String fit, String silhouette, String length) {
        return new FashionReferenceGarment(
                1L, 1L, 1, "测试单品", category, subCategory, "UNISEX", color,
                List.of(), List.of(), List.of(), fit, "SOLID", silhouette, length, materials,
                List.of(), List.of(), 1, "FULL", null, null, "{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}");
    }

    private static FashionReferenceGarment garmentWithConstruction(String category, String subCategory, String color,
            List<String> materials, String fit, String silhouette, String length, String sleeve,
            String collar, String closure, String legShape) {
        return new FashionReferenceGarment(
                1L, 1L, 1, "测试单品", category, subCategory, "UNISEX", color,
                List.of(), List.of(), List.of(), fit, "SOLID", silhouette, length,
                sleeve, collar, closure, legShape, materials, List.of(), List.of(),
                1, "FULL", null, null, "{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}");
    }
}
