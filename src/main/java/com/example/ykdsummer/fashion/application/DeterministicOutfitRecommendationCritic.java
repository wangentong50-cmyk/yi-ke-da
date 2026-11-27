package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionImageAsset;
import com.example.ykdsummer.fashion.domain.OutfitRecommendationRequest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Deterministic hard Critic used before recommendation snapshot persistence.
 * It is intentionally cheap and side-effect free so a future LLM Critic can
 * be added behind the same interface without weakening these invariants.
 */
@Component
public class DeterministicOutfitRecommendationCritic implements OutfitRecommendationCritic {
    private static final Set<String> SUPPORTED_ROLES = Set.of("TOP", "BOTTOM", "OUTERWEAR");

    @Override
    public OutfitRecommendationCriticReview review(OutfitRecommendationCriticInput input) {
        List<String> blocking = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (input == null) {
            blocking.add("input_missing");
            return new OutfitRecommendationCriticReview(blocking, warnings);
        }
        if (input.anchorWardrobeItemId() < 0) blocking.add("anchor_id_invalid");
        if (!input.engineResultPresent()) blocking.add("engine_result_missing");
        if (input.maxResults() < 1) blocking.add("max_results_invalid");
        if (input.candidates().isEmpty() && !input.noCandidateExplanation()) {
            blocking.add("empty_result_without_explanation");
        }

        Set<String> candidateKeys = new HashSet<>();
        for (int index = 0; index < input.candidates().size(); index++) {
            OutfitRecommendationCriticInput.Candidate candidate = input.candidates().get(index);
            String prefix = "candidate[" + index + "]";
            if (candidate == null) {
                blocking.add(prefix + ".missing");
                continue;
            }
            if (!Double.isFinite(candidate.totalScore())
                    || candidate.totalScore() < 0d || candidate.totalScore() > 100d) {
                blocking.add(prefix + ".score_out_of_range");
            }
            if (candidate.items().isEmpty()) {
                blocking.add(prefix + ".items_missing");
                continue;
            }
            if (candidate.candidateKey().isBlank()) blocking.add(prefix + ".candidate_key_missing");
            String expectedKey = canonicalCandidateKey(candidate.items());
            if (!candidate.candidateKey().isBlank() && !candidate.candidateKey().equals(expectedKey)) {
                blocking.add(prefix + ".candidate_key_mismatch");
            }
            if (!candidateKeys.add(candidate.candidateKey())) {
                blocking.add(prefix + ".duplicate_candidate");
            }

            Set<Long> itemIds = new HashSet<>();
            Set<String> roles = new HashSet<>();
            for (Map.Entry<String, OutfitRecommendationCriticInput.Item> entry : candidate.items().entrySet()) {
                String role = safe(entry.getKey()).toUpperCase(java.util.Locale.ROOT);
                OutfitRecommendationCriticInput.Item item = entry.getValue();
                if (!SUPPORTED_ROLES.contains(role) || !roles.add(role)) {
                    blocking.add(prefix + ".unsupported_or_duplicate_role");
                }
                if (item == null || item.wardrobeItemId() <= 0) {
                    blocking.add(prefix + ".invalid_wardrobe_item");
                    continue;
                }
                if (!role.equals(item.role())) blocking.add(prefix + ".role_mismatch");
                if (!itemIds.add(item.wardrobeItemId())) {
                    blocking.add(prefix + ".duplicate_wardrobe_item");
                }
                if (!renderable(item)) blocking.add(prefix + ".image_not_renderable");
            }
            if (!roles.contains("TOP") || !roles.contains("BOTTOM")) {
                blocking.add(prefix + ".incomplete_roles");
            }
            if (input.anchorWardrobeItemId() > 0 && !itemIds.contains(input.anchorWardrobeItemId())) {
                blocking.add(prefix + ".anchor_not_preserved");
            }
            if (candidate.evidence().isEmpty()) {
                warnings.add(prefix + ".evidence_empty");
            } else {
                for (int evidenceIndex = 0; evidenceIndex < candidate.evidence().size(); evidenceIndex++) {
                    OutfitRecommendationCriticInput.Evidence evidence = candidate.evidence().get(evidenceIndex);
                    String evidencePrefix = prefix + ".evidence[" + evidenceIndex + "]";
                    if (evidence == null) {
                        blocking.add(evidencePrefix + ".missing");
                        continue;
                    }
                    if (evidence.referenceLookId() <= 0 || evidence.referenceCode().isBlank()) {
                        blocking.add(evidencePrefix + ".reference_invalid");
                    }
                    if (!Double.isFinite(evidence.support())
                            || evidence.support() < 0d || evidence.support() > 1d) {
                        blocking.add(evidencePrefix + ".support_out_of_range");
                    }
                }
            }
            candidate.breakdown().forEach((dimension, value) -> {
                if (safe(dimension).isBlank() || value == null
                        || !Double.isFinite(value) || value < 0d || value > 1d) {
                    blocking.add(prefix + ".invalid_breakdown");
                }
            });
        }
        if (input.candidates().size() > input.maxResults()) {
            blocking.add("result_count_exceeds_request");
        }
        return new OutfitRecommendationCriticReview(blocking, warnings);
    }

    /** Compatibility helper for tests and non-Spring callers. */
    public OutfitRecommendationCriticReview review(
            OutfitRecommendationRequest request,
            long anchorWardrobeItemId,
            OutfitRecommendationEngine.EngineResult decision,
            Map<Long, FashionImageAsset> images
    ) {
        return review(OutfitRecommendationCriticInput.from(
                request, anchorWardrobeItemId, decision, images));
    }

    private static boolean renderable(OutfitRecommendationCriticInput.Item item) {
        return item.sourceAssetVersionId() > 0
                && !safe(item.sourceAssetId()).isBlank() && item.sourceAssetVersion() > 0;
    }

    private static String canonicalCandidateKey(
            Map<String, OutfitRecommendationCriticInput.Item> items
    ) {
        return items.entrySet().stream()
                .filter(entry -> entry.getKey() != null && entry.getValue() != null)
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> safe(entry.getKey()).toUpperCase(java.util.Locale.ROOT)
                        + "=" + entry.getValue().wardrobeItemId())
                .collect(java.util.stream.Collectors.joining("|"));
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }
}
