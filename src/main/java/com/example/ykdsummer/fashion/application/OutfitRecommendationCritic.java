package com.example.ykdsummer.fashion.application;

/**
 * Read-only review boundary for one recommendation result.
 *
 * <p>The implementation may be deterministic code or a bounded LLM adapter,
 * but it must consume the redacted critic input and must not write business
 * state. The main recommendation flow remains responsible for deciding
 * whether a rejected result can be repaired or should be discarded.</p>
 */
public interface OutfitRecommendationCritic {
    OutfitRecommendationCriticReview review(OutfitRecommendationCriticInput input);
}
