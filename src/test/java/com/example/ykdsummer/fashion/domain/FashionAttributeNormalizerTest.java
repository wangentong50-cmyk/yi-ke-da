package com.example.ykdsummer.fashion.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Regression coverage for canonical fashion attribute families. */
class FashionAttributeNormalizerTest {

    @Test
    void sharesChineseCanonicalValuesAcrossSearchAndRecommendation() {
        assertThat(FashionAttributeNormalizer.token("浅灰色")).isEqualTo("LIGHT_GRAY");
        assertThat(FashionAttributeNormalizer.token("通勤")).isEqualTo("COMMUTE");
        assertThat(FashionAttributeNormalizer.token("宽松")).isEqualTo("RELAXED");
        assertThat(FashionAttributeNormalizer.token("裤子")).isEqualTo("PANTS");
        assertThat(FashionAttributeNormalizer.token("短裤")).isEqualTo("SHORTS");
        assertThat(FashionAttributeNormalizer.token("浅紫色")).isEqualTo("LIGHT_PURPLE");
        assertThat(FashionAttributeNormalizer.token("休闲裤")).isEqualTo("CASUAL_PANTS");
        assertThat(FashionAttributeNormalizer.token("宽腿裤")).isEqualTo("PANTS");
        assertThat(FashionAttributeNormalizer.token("宽腿")).isEqualTo("WIDE_LEG");
        assertThat(FashionAttributeNormalizer.token("深棕色")).isEqualTo("DARK_BROWN");
        assertThat(FashionAttributeNormalizer.token("棕灰色")).isEqualTo("BROWN");
        assertThat(FashionAttributeNormalizer.token("米灰色")).isEqualTo("BEIGE");
        assertThat(FashionAttributeNormalizer.token("轻松")).isEqualTo("CASUAL");
        assertThat(FashionAttributeNormalizer.token("好看")).isEmpty();
        assertThat(FashionAttributeNormalizer.colorVariants("蓝色"))
                .contains("BLUE", "NAVY", "DARK_BLUE", "LIGHT_BLUE", "SKY_BLUE", "DENIM_BLUE", "BLUE_GRAY");
        assertThat(FashionAttributeNormalizer.colorVariants("深棕色"))
                .containsExactlyInAnyOrder("DARK_BROWN");
        assertThat(FashionAttributeNormalizer.colorVariants("米白色"))
                .containsExactlyInAnyOrder("OFF_WHITE", "IVORY");
        assertThat(FashionAttributeNormalizer.colorVariants("浅色"))
                .contains("WHITE", "OFF_WHITE", "IVORY", "CREAM", "LIGHT_GRAY", "BEIGE",
                        "LIGHT_KHAKI", "LIGHT_BLUE", "SKY_BLUE")
                .doesNotContain("BLUE", "NAVY", "DARK_BLUE");
        assertThat(FashionAttributeNormalizer.tokens(List.of("春秋")))
                .containsExactly("SPRING", "AUTUMN");
    }

    @Test
    void treatsAllSeasonWardrobeItemsAsCompatibleWithASummerFilter() {
        WardrobeItem item = new WardrobeItem(1L, 1L, "instance", "牛仔蓝直筒裤",
                "BOTTOM", "JEANS", "DENIM_BLUE", List.of(), List.of("CASUAL"),
                "STRAIGHT", "SOLID", List.of("ALL_SEASON"), List.of("DAILY"),
                "DENIM", "ACTIVE", "SUCCEEDED", 1, null,
                "USER_CONFIRMED", "", "1.0.0", "{}", Instant.now(), Instant.now());
        WardrobeSearchCriteria criteria = WardrobeSearchCriteria.from(
                "裤子", null, List.of(), null, null,
                List.of("夏季"), List.of(), null);

        assertThat(criteria.matches(item)).isTrue();
    }

    @Test
    void treatsGraphicAndLetterPatternsAsPrintQueries() {
        WardrobeSearchCriteria criteria = WardrobeSearchCriteria.from(
                "T恤", null, List.of(), null, "印花", List.of(), List.of(), null);
        assertThat(criteria.matches(new FashionReferenceGarment(
                1L, 1L, 1, "白色小图案T恤", "TOP", "T_SHIRT", "UNISEX", "WHITE",
                List.of(), List.of(), List.of("CASUAL"), "REGULAR", "GRAPHIC", "H_LINE", "REGULAR",
                List.of("COTTON_BLEND"), List.of("SUMMER"), List.of("DAILY"), 1, "FULL",
                null, null, "{}"))).isTrue();
    }
}
