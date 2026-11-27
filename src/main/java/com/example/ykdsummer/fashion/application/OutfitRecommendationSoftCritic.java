package com.example.ykdsummer.fashion.application;

/**
 * Optional semantic review after the deterministic hard quality gate.
 *
 * <p>This role is read-only and advisory. A {@code REVISE} decision may enter
 * one backend-owned repair pass, but it never owns wardrobe, image, or
 * persistence tools.</p>
 */
public interface OutfitRecommendationSoftCritic {
    OutfitRecommendationCriticReview review(OutfitRecommendationCriticInput input);

    static OutfitRecommendationSoftCritic disabled() {
        return input -> new OutfitRecommendationCriticReview(
                java.util.List.of(), java.util.List.of("soft_critic_disabled"));
    }
}
