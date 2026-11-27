package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.domain.FashionImageAsset;
import com.example.ykdsummer.fashion.domain.OutfitRecommendationRequest;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OutfitRecommendationCriticTest {

    private final DeterministicOutfitRecommendationCritic critic =
            new DeterministicOutfitRecommendationCritic();

    @Test
    void acceptsRenderableCandidateAndReportsEmptyEvidenceAsAWarning() {
        WardrobeItem top = wardrobe(42L, "白色短袖", "TOP", "T_SHIRT", "WHITE");
        WardrobeItem bottom = wardrobe(43L, "深蓝直筒裤", "BOTTOM", "STRAIGHT_PANTS", "NAVY");
        OutfitRecommendationEngine.Candidate candidate = candidate(top, bottom, 87d);

        OutfitRecommendationCriticReview review = critic.review(
                request(42L, 3), 42L,
                new OutfitRecommendationEngine.EngineResult(List.of(candidate), null),
                Map.of(42L, image(101L, "top"), 43L, image(102L, "bottom")));

        assertThat(review.accepted()).isTrue();
        assertThat(review.blockingIssues()).isEmpty();
        assertThat(review.warnings()).containsExactly("candidate[0].evidence_empty");
    }

    @Test
    void rejectsCandidateThatDropsTheAnchorOrHasNoRenderableImage() {
        WardrobeItem bottom = wardrobe(43L, "深蓝直筒裤", "BOTTOM", "STRAIGHT_PANTS", "NAVY");
        OutfitRecommendationCriticReview review = critic.review(
                request(42L, 3), 42L,
                new OutfitRecommendationEngine.EngineResult(
                        List.of(candidate(wardrobe(99L, "黑色短袖", "TOP", "T_SHIRT", "BLACK"), bottom, 87d)), null),
                Map.of(43L, image(102L, "bottom")));

        assertThat(review.accepted()).isFalse();
        assertThat(review.blockingIssues()).contains(
                "candidate[0].image_not_renderable", "candidate[0].anchor_not_preserved");
    }

    @Test
    void rejectsDuplicateCandidatesAndResultsAboveRequestedLimit() {
        WardrobeItem top = wardrobe(42L, "白色短袖", "TOP", "T_SHIRT", "WHITE");
        WardrobeItem bottom = wardrobe(43L, "深蓝直筒裤", "BOTTOM", "STRAIGHT_PANTS", "NAVY");
        OutfitRecommendationEngine.Candidate candidate = candidate(top, bottom, 87d);

        OutfitRecommendationCriticReview review = critic.review(
                request(42L, 1), 42L,
                new OutfitRecommendationEngine.EngineResult(List.of(candidate, candidate), null),
                Map.of(42L, image(101L, "top"), 43L, image(102L, "bottom")));

        assertThat(review.accepted()).isFalse();
        assertThat(review.blockingIssues()).contains(
                "candidate[1].duplicate_candidate", "result_count_exceeds_request");
    }

    @Test
    void rejectsMissingEngineResultAndUnexplainedEmptyResult() {
        OutfitRecommendationCriticReview missingEngine = critic.review(
                request(42L, 3), 42L, null, Map.of());
        OutfitRecommendationCriticReview unexplainedEmpty = critic.review(
                request(42L, 3), 42L,
                new OutfitRecommendationEngine.EngineResult(List.of(), null), Map.of());

        assertThat(missingEngine.blockingIssues()).contains("engine_result_missing");
        assertThat(unexplainedEmpty.blockingIssues()).contains("empty_result_without_explanation");
    }

    @Test
    void rejectsOnePieceOrRoleMismatchedCandidates() {
        WardrobeItem top = wardrobe(42L, "白色短袖", "TOP", "T_SHIRT", "WHITE");
        Map<String, OutfitRecommendationCriticInput.Item> items = new LinkedHashMap<>();
        items.put("TOP", new OutfitRecommendationCriticInput.Item(42L, "BOTTOM", 101L, "top", 1));
        OutfitRecommendationCriticInput.Candidate candidate = new OutfitRecommendationCriticInput.Candidate(
                "TOP=42", 80d, items, Map.of("evidence", 0.8d), List.of());

        OutfitRecommendationCriticReview review = critic.review(new OutfitRecommendationCriticInput(
                42L, 3, true, false, List.of(candidate)));

        assertThat(review.accepted()).isFalse();
        assertThat(review.blockingIssues()).contains(
                "candidate[0].role_mismatch", "candidate[0].incomplete_roles");
    }

    @Test
    void rejectsForgedCandidateKeyAndInvalidEvidenceReference() {
        Map<String, OutfitRecommendationCriticInput.Item> items = new LinkedHashMap<>();
        items.put("TOP", new OutfitRecommendationCriticInput.Item(42L, "TOP", 101L, "top", 1));
        items.put("BOTTOM", new OutfitRecommendationCriticInput.Item(43L, "BOTTOM", 102L, "bottom", 1));
        OutfitRecommendationCriticInput.Candidate candidate = new OutfitRecommendationCriticInput.Candidate(
                "TOP=999|BOTTOM=43", 80d, items, Map.of("evidence", 0.8d),
                List.of(new OutfitRecommendationCriticInput.Evidence(0L, "", 1.2d)));

        OutfitRecommendationCriticReview review = critic.review(new OutfitRecommendationCriticInput(
                42L, 3, true, false, List.of(candidate)));

        assertThat(review.accepted()).isFalse();
        assertThat(review.blockingIssues()).contains(
                "candidate[0].candidate_key_mismatch",
                "candidate[0].evidence[0].reference_invalid",
                "candidate[0].evidence[0].support_out_of_range");
    }

    private static OutfitRecommendationEngine.Candidate candidate(
            WardrobeItem top, WardrobeItem bottom, double score
    ) {
        Map<String, WardrobeItem> items = new LinkedHashMap<>();
        items.put("TOP", top);
        items.put("BOTTOM", bottom);
        return new OutfitRecommendationEngine.Candidate(
                items, score, Map.of("evidence", score / 100d), List.of());
    }

    private static OutfitRecommendationRequest request(long anchor, int maxResults) {
        return new OutfitRecommendationRequest(
                "critic-user", anchor, List.of(), List.of(), "", List.of(), "", maxResults);
    }

    private static FashionImageAsset image(long versionId, String assetId) {
        return new FashionImageAsset(versionId, assetId, 1, "image/png");
    }

    private static WardrobeItem wardrobe(
            long id, String name, String parent, String category, String color
    ) {
        Instant now = Instant.now();
        return new WardrobeItem(id, 1L, "instance", name, parent, category, color, List.of(),
                List.of("MINIMAL"), "REGULAR", "SOLID", List.of("SUMMER"), List.of("COMMUTE"),
                "COTTON", "ACTIVE", "SUCCEEDED", 1, BigDecimal.ONE,
                "USER_CONFIRMED", "", "1.0.0", "{}", now, now);
    }
}
