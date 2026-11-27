package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionImageAsset;
import com.example.ykdsummer.fashion.domain.OutfitRecommendationRequest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Redacted facts that may be passed to a future Critic Agent.
 *
 * <p>It deliberately does not expose {@code WardrobeItem}, raw attributes,
 * user IDs, or repository handles. This keeps the child task focused on
 * checking the proposed result rather than re-querying or mutating the
 * user's wardrobe.</p>
 */
public record OutfitRecommendationCriticInput(
        long anchorWardrobeItemId,
        int maxResults,
        boolean engineResultPresent,
        boolean noCandidateExplanation,
        List<Candidate> candidates,
        List<String> requestFacts
) {
    public OutfitRecommendationCriticInput {
        maxResults = Math.max(0, maxResults);
        candidates = immutableListAllowingNull(candidates);
        requestFacts = immutableStrings(requestFacts);
    }

    /** Compatibility constructor for callers that only need structural facts. */
    public OutfitRecommendationCriticInput(
            long anchorWardrobeItemId,
            int maxResults,
            boolean engineResultPresent,
            boolean noCandidateExplanation,
            List<Candidate> candidates
    ) {
        this(anchorWardrobeItemId, maxResults, engineResultPresent, noCandidateExplanation,
                candidates, List.of());
    }

    public record Candidate(
            String candidateKey,
            double totalScore,
            Map<String, Item> items,
            Map<String, Double> breakdown,
            List<Evidence> evidence
    ) {
        public Candidate {
            candidateKey = safe(candidateKey);
            items = immutableMapAllowingNull(items);
            breakdown = immutableMapAllowingNull(breakdown);
            evidence = immutableListAllowingNull(evidence);
        }
    }

    public record Item(
            long wardrobeItemId,
            String role,
            long sourceAssetVersionId,
            String sourceAssetId,
            int sourceAssetVersion,
            String descriptor
    ) {
        public Item {
            role = safe(role).toUpperCase(java.util.Locale.ROOT);
            sourceAssetId = safe(sourceAssetId);
            descriptor = safe(descriptor);
        }

        /** Compatibility constructor for the original structural-only payload. */
        public Item(
                long wardrobeItemId,
                String role,
                long sourceAssetVersionId,
                String sourceAssetId,
                int sourceAssetVersion
        ) {
            this(wardrobeItemId, role, sourceAssetVersionId, sourceAssetId, sourceAssetVersion, "");
        }
    }

    public record Evidence(long referenceLookId, String referenceCode, double support) {
        public Evidence {
            referenceCode = safe(referenceCode);
        }
    }

    /** Builds the child-task payload from internal engine data without leaking raw domain objects. */
    public static OutfitRecommendationCriticInput from(
            OutfitRecommendationRequest request,
            long anchorWardrobeItemId,
            OutfitRecommendationEngine.EngineResult decision,
            Map<Long, FashionImageAsset> images
    ) {
        int maxResults = request == null ? 0 : request.maxResults();
        List<Candidate> candidates = new ArrayList<>();
        if (decision != null && decision.candidates() != null) {
            for (OutfitRecommendationEngine.Candidate candidate : decision.candidates()) {
                if (candidate == null) {
                    candidates.add(null);
                    continue;
                }
                Map<String, Item> items = new LinkedHashMap<>();
                candidate.items().forEach((role, wardrobeItem) -> {
                    if (wardrobeItem == null) {
                        items.put(role, null);
                        return;
                    }
                    FashionImageAsset image = images == null ? null : images.get(wardrobeItem.id());
                    items.put(role, new Item(
                            wardrobeItem.id(), OutfitRecommendationEngine.role(wardrobeItem),
                            image == null ? 0L : image.assetVersionId(),
                            image == null ? "" : image.assetId(),
                            image == null ? 0 : image.version(),
                            descriptor(wardrobeItem)));
                });
                List<Evidence> evidence = candidate.evidence().stream()
                        .map(value -> value == null ? null
                                : new Evidence(value.referenceLookId(), value.referenceCode(), value.support()))
                        .toList();
                candidates.add(new Candidate(candidate.key(), candidate.totalScore(), items,
                        candidate.breakdown(), evidence));
            }
        }
        return new OutfitRecommendationCriticInput(
                anchorWardrobeItemId, maxResults, decision != null,
                decision != null && decision.missingItem() != null, candidates, requestFacts(request));
    }

    private static List<String> requestFacts(OutfitRecommendationRequest request) {
        if (request == null) return List.of();
        List<String> facts = new ArrayList<>();
        addFact(facts, "occasion", request.occasionTags());
        addFact(facts, "season", request.seasonTags());
        addFact(facts, "style", request.styleTags());
        addFact(facts, "weather", request.weatherSummary());
        addFact(facts, "targetTime", request.targetTime());
        return List.copyOf(facts);
    }

    private static String descriptor(com.example.ykdsummer.fashion.domain.WardrobeItem item) {
        List<String> values = new ArrayList<>();
        add(values, item.displayName());
        add(values, item.parentCategoryCode());
        add(values, item.categoryCode());
        add(values, item.colorPrimary());
        if (item.styleTags() != null) item.styleTags().forEach(value -> add(values, value));
        add(values, item.fitCode());
        add(values, item.patternCode());
        add(values, item.material());
        return String.join(" ", values);
    }

    private static void addFact(List<String> facts, String name, List<String> values) {
        if (values == null || values.isEmpty()) return;
        String joined = values.stream().filter(value -> value != null && !value.isBlank())
                .map(String::strip).reduce((left, right) -> left + "," + right).orElse("");
        if (!joined.isBlank()) facts.add(name + "=" + joined);
    }

    private static void addFact(List<String> facts, String name, String value) {
        if (value != null && !value.isBlank()) facts.add(name + "=" + value.strip());
    }

    private static void add(List<String> values, String value) {
        if (value != null && !value.isBlank()) values.add(value.strip());
    }

    private static <T> List<T> immutableListAllowingNull(List<T> values) {
        return values == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(values));
    }

    private static <K, V> Map<K, V> immutableMapAllowingNull(Map<K, V> values) {
        return values == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    private static List<String> immutableStrings(List<String> values) {
        if (values == null) return List.of();
        return values.stream().filter(value -> value != null && !value.isBlank())
                .map(value -> value.replace('\u0000', ' ').strip()).toList();
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }
}
