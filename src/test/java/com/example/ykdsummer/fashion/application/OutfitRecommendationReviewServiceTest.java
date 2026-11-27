package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.fashion.domain.OutfitRecommendationResult;
import com.example.ykdsummer.fashion.domain.OutfitRenderStatus;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.example.ykdsummer.fashion.persistence.OutfitRecommendationRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class OutfitRecommendationReviewServiceTest {

    @Test
    void reviewsSavedOutfitsWithRealWardrobeAttributesAndFindsLowestOption() {
        FashionCoreService wardrobe = mock(FashionCoreService.class);
        OutfitRecommendationRepository repository = mock(OutfitRecommendationRepository.class);
        FashionSelectedOutfitStore selected = mock(FashionSelectedOutfitStore.class);
        when(selected.current("user-1")).thenReturn(Optional.empty());
        when(repository.latest("user-1")).thenReturn(Optional.of(result()));
        when(wardrobe.activeWardrobeItems("user-1", 1000)).thenReturn(List.of(
                item(11, "黑色衬衫", "SHIRT", "BLACK", List.of("BUSINESS"), "TAILORED", "SOLID", "COTTON"),
                item(12, "深灰直筒裤", "TROUSERS", "GRAY", List.of("BUSINESS"), "STRAIGHT", "SOLID", "COTTON"),
                item(21, "红色印花T恤", "T_SHIRT", "RED", List.of("CASUAL"), "OVERSIZED", "PRINT", "POLYESTER"),
                item(22, "绿色运动裤", "SWEATPANTS", "GREEN", List.of("SPORT"), "LOOSE", "SOLID", "POLYESTER")));

        OutfitRecommendationReviewService service =
                new OutfitRecommendationReviewService(wardrobe, repository, selected);

        OutfitRecommendationReviewService.ReviewResult review = service.review("user-1", null);

        assertThat(review.completed()).isTrue();
        assertThat(review.options()).hasSize(2);
        assertThat(review.lowestRank()).isEqualTo(2);
        assertThat(review.options().getFirst().formality()).isGreaterThan(review.options().get(1).formality());
        assertThat(review.options().getFirst().colorHarmony()).isGreaterThan(review.options().get(1).colorHarmony());
        assertThat(service.userFacingText(review)).contains("正式度", "舒适度", "颜色协调性", "第2套");
    }

    @Test
    void reportsEvidenceGapsInsteadOfInventingMissingAttributes() {
        FashionCoreService wardrobe = mock(FashionCoreService.class);
        OutfitRecommendationRepository repository = mock(OutfitRecommendationRepository.class);
        FashionSelectedOutfitStore selected = mock(FashionSelectedOutfitStore.class);
        when(selected.current("user-1")).thenReturn(Optional.empty());
        when(repository.latest("user-1")).thenReturn(Optional.of(resultWithUnknownAttributes()));
        when(wardrobe.activeWardrobeItems("user-1", 1000)).thenReturn(List.of(
                item(31, "衣物", "", "", List.of(), "", "", "", List.of(), List.of()),
                item(32, "衣物", "", "", List.of(), "", "", "", List.of(), List.of())));

        OutfitRecommendationReviewService.ReviewResult review =
                new OutfitRecommendationReviewService(wardrobe, repository, selected).review("user-1", null);

        assertThat(review.completed()).isTrue();
        assertThat(review.options().getFirst().missingFields()).isNotEmpty();
        assertThat(review.options().getFirst().confidence()).isEqualTo("LOW");
        assertThat(review.options().getFirst().formality()).isNull();
        assertThat(review.options().getFirst().colorHarmony()).isNull();
    }

    private static OutfitRecommendationResult result() {
        return new OutfitRecommendationResult("r1", 0, List.of(
                option(1, 11, "黑色衬衫", "SHIRT", "BLACK", 12, "深灰直筒裤", "TROUSERS", "GRAY"),
                option(2, 21, "红色印花T恤", "T_SHIRT", "RED", 22, "绿色运动裤", "SWEATPANTS", "GREEN")),
                null, Instant.now());
    }

    private static OutfitRecommendationResult resultWithUnknownAttributes() {
        return new OutfitRecommendationResult("r2", 0, List.of(
                option(1, 31, "衣物", "", "", 32, "衣物", "", "")), null, Instant.now());
    }

    private static OutfitRecommendationResult.Option option(
            int rank, long topId, String topName, String topCategory, String topColor,
            long bottomId, String bottomName, String bottomCategory, String bottomColor
    ) {
        return new OutfitRecommendationResult.Option(
                "o" + rank, rank,
                List.of(
                        new OutfitRecommendationResult.Item(topId, "TOP", topName, topCategory, topColor, 1, "a" + topId, 1),
                        new OutfitRecommendationResult.Item(bottomId, "BOTTOM", bottomName, bottomCategory, bottomColor, 1, "a" + bottomId, 1)),
                80d, Map.of("color", .8d), List.of(), topName + " + " + bottomName,
                OutfitRenderStatus.SUCCEEDED, "", 0, "");
    }

    private static WardrobeItem item(
            long id, String name, String category, String color, List<String> styles,
            String fit, String pattern, String material
    ) {
        return item(id, name, category, color, styles, fit, pattern, material,
                List.of("SPRING"), List.of("BUSINESS"));
    }

    private static WardrobeItem item(
            long id, String name, String category, String color, List<String> styles,
            String fit, String pattern, String material, List<String> seasons, List<String> occasions
    ) {
        return new WardrobeItem(id, 1, "instance-" + id, name, "", category, color, List.of(), styles,
                fit, pattern, seasons, occasions, material, "ACTIVE", "SUCCEEDED", 1,
                BigDecimal.ONE, "TEST", "", "1.0.0", "{}", Instant.now(), Instant.now());
    }
}
