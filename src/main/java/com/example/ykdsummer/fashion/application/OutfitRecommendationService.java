package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionRequestedResultCount;
import com.example.ykdsummer.fashion.config.OutfitRecommendationProperties;
import com.example.ykdsummer.fashion.domain.FashionImageAsset;
import com.example.ykdsummer.fashion.domain.FashionUserPreference;
import com.example.ykdsummer.fashion.domain.OutfitRecommendationRequest;
import com.example.ykdsummer.fashion.domain.OutfitRecommendationResult;
import com.example.ykdsummer.fashion.domain.OutfitRenderStatus;
import com.example.ykdsummer.fashion.domain.SemanticReferenceGarmentMatch;
import com.example.ykdsummer.fashion.domain.FashionAttributeNormalizer;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;
import com.example.ykdsummer.fashion.persistence.OutfitRecommendationRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Orchestrates user-scoped wardrobe facts, public evidence retrieval, deterministic ranking, and snapshot persistence. */
@Service
@ConditionalOnBean({FashionReferenceSemanticSearchService.class, OutfitRecommendationRepository.class})
@ConditionalOnProperty(prefix = "app.fashion.outfit-recommendation", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class OutfitRecommendationService {
    private static final int INTERNAL_CANDIDATE_CAP = 50;
    private final FashionCoreService wardrobe;
    private final FashionReferenceSemanticSearchService publicSearch;
    private final OutfitRecommendationEngine engine;
    private final OutfitRecommendationCritic critic;
    private final OutfitRecommendationRepository recommendations;
    private final OutfitRecommendationProperties properties;
    private volatile OutfitRecommendationSoftCritic softCritic = OutfitRecommendationSoftCritic.disabled();
    private DurableProviderTaskScope costScopes;

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setCostScopes(DurableProviderTaskScope value) { costScopes=value; }

    public OutfitRecommendationService(
            FashionCoreService wardrobe,
            FashionReferenceSemanticSearchService publicSearch,
            OutfitRecommendationEngine engine,
            OutfitRecommendationRepository recommendations,
            OutfitRecommendationProperties properties
    ) {
        this(wardrobe, publicSearch, engine, new DeterministicOutfitRecommendationCritic(), recommendations, properties);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public OutfitRecommendationService(
            FashionCoreService wardrobe,
            FashionReferenceSemanticSearchService publicSearch,
            OutfitRecommendationEngine engine,
            OutfitRecommendationCritic critic,
            OutfitRecommendationRepository recommendations,
            OutfitRecommendationProperties properties
    ) {
        this.wardrobe = wardrobe;
        this.publicSearch = publicSearch;
        this.engine = engine;
        this.critic = critic;
        this.recommendations = recommendations;
        this.properties = properties;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSoftCritic(OutfitRecommendationSoftCritic softCritic) {
        this.softCritic = softCritic == null ? OutfitRecommendationSoftCritic.disabled() : softCritic;
    }

    public OutfitRecommendationResult recommend(OutfitRecommendationRequest request) {
        return recommend(request, Set.of());
    }

    public OutfitRecommendationResult recommend(
            OutfitRecommendationRequest request, Set<String> excludedOutfitKeys
    ) {
        if (request == null || request.externalUserId().isBlank()) {
            throw new IllegalArgumentException("Current user is required");
        }
        Set<String> exclusions = excludedOutfitKeys == null ? Set.of() : Set.copyOf(excludedOutfitKeys);
        if (request.anchorWardrobeItemId() <= 0) return recommendFromWholeWardrobe(request, exclusions);
        return recommendWithAnchor(request, exclusions);
    }

    private OutfitRecommendationResult recommendWithAnchor(
            OutfitRecommendationRequest request, Set<String> exclusions
    ) {
        WardrobeItem anchor = wardrobe.ownedWardrobeItem(request.externalUserId(), request.anchorWardrobeItemId())
                .orElseThrow(() -> new IllegalArgumentException(
                        "The selected wardrobe item is not active or does not belong to the current user"));
        List<WardrobeItem> active = wardrobe.activeWardrobeItems(request.externalUserId(), 1000);
        Map<Long, FashionImageAsset> images = wardrobe.primaryWardrobeImages(request.externalUserId(),
                active.stream().map(WardrobeItem::id).toList());
        FashionImageAsset anchorImage = images.get(anchor.id());
        if (anchorImage == null) {
            throw new IllegalArgumentException("The selected wardrobe item has no usable primary image");
        }
        List<WardrobeItem> renderable = active.stream().filter(item -> images.containsKey(item.id())).toList();
        WardrobeSearchCriteria sameRole = WardrobeSearchCriteria.from(
                OutfitRecommendationEngine.role(anchor), null, List.of(), null, null,
                List.of(), List.of(), null);
        List<SemanticReferenceGarmentMatch> publicMatches = publicSearch.searchGarments(
                semanticQuery(anchor, request), sameRole, properties.getPublicCandidateLimit());
        List<FashionUserPreference> preferences = wardrobe.preferences(request.externalUserId());
        Set<Long> recent = recommendations.recentlyRecommendedItemIds(request.externalUserId(), 60);
        OutfitRecommendationEngine.EngineResult decision = engine.recommend(
                anchor, renderable, publicMatches, preferences, recent, expanded(request, exclusions));
        decision = exclude(decision, exclusions, request.maxResults());

        return persist(request, anchor.id(), decision, images, repairExclusions -> {
            Set<String> allExclusions = mergeExclusions(exclusions, repairExclusions);
            OutfitRecommendationEngine.EngineResult repaired = engine.recommend(
                    anchor, renderable, publicMatches, preferences, recent, expanded(request, allExclusions));
            return exclude(repaired, allExclusions, request.maxResults());
        });
    }

    /**
     * Complete-wardrobe mode.  It uses the existing evidence-based anchor
     * engine for a bounded set of real wardrobe items, then merges the resulting
     * real-item combinations.  No public/reference garment is ever returned as
     * a user's wardrobe item.
     */
    private OutfitRecommendationResult recommendFromWholeWardrobe(
            OutfitRecommendationRequest request, Set<String> exclusions
    ) {
        List<WardrobeItem> active = wardrobe.activeWardrobeItems(request.externalUserId(), 1000);
        Map<Long, FashionImageAsset> images = wardrobe.primaryWardrobeImages(request.externalUserId(),
                active.stream().map(WardrobeItem::id).toList());
        List<WardrobeItem> renderable = active.stream()
                .filter(item -> images.containsKey(item.id()))
                .filter(item -> Set.of("TOP", "BOTTOM", "OUTERWEAR").contains(OutfitRecommendationEngine.role(item)))
                .toList();
        List<WardrobeItem> anchors = selectWholeWardrobeAnchors(renderable, request);
        if (anchors.isEmpty()) {
            return persist(request, 0L,
                    new OutfitRecommendationEngine.EngineResult(List.of(),
                            new OutfitRecommendationResult.MissingItem("TOP/BOTTOM",
                                    "个人衣橱里暂时没有可用于搭配的上衣或下装图片", 0, 0d)), images, null);
        }

        List<FashionUserPreference> preferences = wardrobe.preferences(request.externalUserId());
        Set<Long> recent = recommendations.recentlyRecommendedItemIds(request.externalUserId(), 60);
        OutfitRecommendationEngine.EngineResult decision = recommendWholeWardrobeDecision(
                request, exclusions, renderable, anchors, preferences, recent);
        return persist(request, 0L, decision, images, repairExclusions ->
                recommendWholeWardrobeDecision(request, mergeExclusions(exclusions, repairExclusions),
                        renderable, anchors, preferences, recent));
    }

    /**
     * Select a bounded, role-balanced anchor pool without inheriting the
     * repository's updated_at ordering.  The engine still sees the complete
     * renderable wardrobe as companions; this pool only controls which items
     * initiate public-evidence lookups for this request.
     */
    private List<WardrobeItem> selectWholeWardrobeAnchors(
            List<WardrobeItem> renderable, OutfitRecommendationRequest request
    ) {
        int budget = Math.max(1, Math.min(renderable.size(), properties.getWardrobeCandidatesPerRole() * 2));
        List<String> roles = List.of("TOP", "BOTTOM", "OUTERWEAR");
        Map<String, List<WardrobeItem>> byRole = new LinkedHashMap<>();
        for (String role : roles) {
            List<WardrobeItem> ranked = renderable.stream()
                    .filter(item -> role.equals(OutfitRecommendationEngine.role(item)))
                    .filter(item -> request.constraints().allows(item, role))
                    .sorted(Comparator.comparingDouble((WardrobeItem item) -> anchorPriority(item, request))
                            .reversed().thenComparingLong(WardrobeItem::id))
                    .toList();
            if (!ranked.isEmpty()) byRole.put(role, ranked);
        }
        List<WardrobeItem> selected = new ArrayList<>();
        for (int index = 0; selected.size() < budget; index++) {
            boolean added = false;
            for (String role : roles) {
                List<WardrobeItem> candidates = byRole.get(role);
                if (candidates == null || index >= candidates.size()) continue;
                selected.add(candidates.get(index));
                added = true;
                if (selected.size() == budget) break;
            }
            if (!added) break;
        }
        return List.copyOf(selected);
    }

    private static double anchorPriority(WardrobeItem item, OutfitRecommendationRequest request) {
        if (item == null || request == null) return 0d;
        Set<String> requestedOccasions = FashionAttributeNormalizer.tokens(request.occasionTags());
        Set<String> requestedSeasons = FashionAttributeNormalizer.tokens(request.seasonTags());
        Set<String> requestedStyles = FashionAttributeNormalizer.tokens(request.styleTags());
        double score = overlap(item.occasionTags(), requestedOccasions) * 4d
                + overlap(item.seasonTags(), requestedSeasons) * 3d
                + overlap(item.styleTags(), requestedStyles) * 2d;
        return score;
    }

    private static int overlap(List<String> actual, Set<String> expected) {
        if (actual == null || expected == null || expected.isEmpty()) return 0;
        Set<String> normalized = FashionAttributeNormalizer.tokens(actual);
        return (int) normalized.stream().filter(expected::contains).count();
    }

    private OutfitRecommendationEngine.EngineResult recommendWholeWardrobeDecision(
            OutfitRecommendationRequest request,
            Set<String> exclusions,
            List<WardrobeItem> renderable,
            List<WardrobeItem> anchors,
            List<FashionUserPreference> preferences,
            Set<Long> recent
    ) {
        Map<String, OutfitRecommendationEngine.Candidate> byKey = new LinkedHashMap<>();
        Map<String, List<SemanticReferenceGarmentMatch>> publicEvidenceCache = new LinkedHashMap<>();
        OutfitRecommendationResult.MissingItem missing = null;
        for (WardrobeItem anchor : anchors) {
            String role = OutfitRecommendationEngine.role(anchor);
            WardrobeSearchCriteria sameRole = WardrobeSearchCriteria.from(role, null, List.of(), null, null,
                    List.of(), List.of(), null);
            String evidenceKey = role + "|" + semanticQuery(anchor, request);
            List<SemanticReferenceGarmentMatch> publicMatches = publicEvidenceCache.computeIfAbsent(
                    evidenceKey, ignored -> publicSearch.searchGarments(
                            semanticQuery(anchor, request), sameRole, properties.getPublicCandidateLimit()));
            OutfitRecommendationEngine.EngineResult decision = engine.recommend(
                    anchor, renderable, publicMatches, preferences, recent, expanded(request, exclusions));
            if (missing == null && decision.missingItem() != null) missing = decision.missingItem();
            for (OutfitRecommendationEngine.Candidate candidate : decision.candidates()) {
                byKey.merge(candidateKey(candidate), candidate,
                        (left, right) -> left.totalScore() >= right.totalScore() ? left : right);
            }
        }
        List<OutfitRecommendationEngine.Candidate> rankedCandidates = byKey.values().stream()
                .filter(candidate -> !exclusions.contains(candidateKey(candidate)))
                .sorted(java.util.Comparator.comparingDouble(OutfitRecommendationEngine.Candidate::totalScore)
                        .reversed().thenComparing(OutfitRecommendationService::candidateKey))
                .toList();
        List<OutfitRecommendationEngine.Candidate> diversified = engine.diversifyCandidates(
                rankedCandidates, request.maxResults());
        // Keep the service defensive for lightweight test doubles and optional
        // engine adapters: a non-empty ranked page must never disappear just
        // because a diversity adapter returned no page.
        List<OutfitRecommendationEngine.Candidate> candidates = diversified == null ||
                (diversified.isEmpty() && !rankedCandidates.isEmpty())
                ? rankedCandidates.stream().limit(request.maxResults()).toList()
                : diversified;
        if (candidates.isEmpty() && !exclusions.isEmpty() && !byKey.isEmpty()) {
            missing = noMoreCandidates();
        }
        if (candidates.isEmpty() && missing == null) {
            missing = new OutfitRecommendationResult.MissingItem("TOP/BOTTOM",
                    "根据当前衣橱图片和公共搭配证据，暂时无法形成完整搭配", 0, 0d);
        }
        return new OutfitRecommendationEngine.EngineResult(candidates, missing);
    }

    private OutfitRecommendationResult persist(
            OutfitRecommendationRequest request,
            long anchorWardrobeItemId,
            OutfitRecommendationEngine.EngineResult decision,
            Map<Long, FashionImageAsset> images,
            DecisionRepair repair) {

        OutfitRecommendationCriticInput criticInput = OutfitRecommendationCriticInput.from(
                request, anchorWardrobeItemId, decision, images);
        OutfitRecommendationCriticReview review = critic.review(criticInput);
        if (!review.accepted()) {
            throw new IllegalStateException("Recommendation quality gate rejected result: "
                    + review.blockingIssues());
        }
        OutfitRecommendationCriticReview softReview = softCritic.review(criticInput);
        if (!softReview.accepted()) {
            Set<String> repairKeys = candidateKeys(decision, softReview.candidateIndexes());
            if (repairKeys.isEmpty()) {
                throw new IllegalStateException("Recommendation soft review requested revision, but no validated candidate was provided: "
                        + softReview.blockingIssues());
            }
            if (repair == null) {
                throw new IllegalStateException("Recommendation soft review requested revision, but this result has no repair path: "
                        + softReview.blockingIssues());
            }
            // The repair is a deterministic engine recomputation. The soft
            // critic already consumed the model slot that led to this branch;
            // charging another model request here would make accounting claim
            // a model call that never happened.
            OutfitRecommendationEngine.EngineResult repaired = repair.recompute(repairKeys);
            if (repaired == null) {
                throw new IllegalStateException("Recommendation repair returned no result: "
                        + softReview.blockingIssues());
            }
            OutfitRecommendationCriticReview repairedReview = critic.review(
                    OutfitRecommendationCriticInput.from(request, anchorWardrobeItemId, repaired, images));
            if (!repairedReview.accepted()) {
                throw new IllegalStateException("Recommendation repair failed the hard quality gate: "
                        + repairedReview.blockingIssues());
            }
            decision = repaired;
        }

        String recommendationId = UUID.randomUUID().toString();
        List<OutfitRecommendationResult.Option> options = new ArrayList<>();
        int rank = 1;
        for (OutfitRecommendationEngine.Candidate candidate : decision.candidates()) {
            List<OutfitRecommendationResult.Item> items = candidate.items().entrySet().stream()
                    .sorted(java.util.Comparator.comparingInt(
                            (Map.Entry<String, WardrobeItem> entry) -> roleOrder(entry.getKey())))
                    .map(entry -> resultItem(entry.getKey(), entry.getValue(), images.get(entry.getValue().id())))
                    .toList();
            options.add(new OutfitRecommendationResult.Option(
                    UUID.randomUUID().toString(), rank++, items, candidate.totalScore(), candidate.breakdown(),
                    candidate.evidence(), summary(items), properties.isSyncRealBoard()
                            ? OutfitRenderStatus.PROCESSING : OutfitRenderStatus.SUBMITTED, "", 0, ""));
        }
        OutfitRecommendationResult result = new OutfitRecommendationResult(recommendationId, anchorWardrobeItemId,
                options, decision.missingItem(), Instant.now());
        return costScopes==null?recommendations.save(request,result):costScopes.submit(
                request.externalUserId(),"OUTFIT_RENDER",()->recommendations.save(request,result),
                saved->saved.options().stream().map(OutfitRecommendationResult.Option::optionId).toList());
    }

    @FunctionalInterface
    private interface DecisionRepair {
        OutfitRecommendationEngine.EngineResult recompute(Set<String> repairExclusions);
    }

    private static Set<String> candidateKeys(
            OutfitRecommendationEngine.EngineResult decision, List<Integer> indexes
    ) {
        if (decision == null || indexes == null || indexes.isEmpty()) return Set.of();
        Set<String> keys = new LinkedHashSet<>();
        for (Integer index : indexes) {
            if (index == null || index < 0 || index >= decision.candidates().size()) continue;
            String key = candidateKey(decision.candidates().get(index));
            if (!key.isBlank()) keys.add(key);
        }
        return Set.copyOf(keys);
    }

    private static Set<String> mergeExclusions(Set<String> original, Set<String> repair) {
        Set<String> merged = new LinkedHashSet<>();
        if (original != null) merged.addAll(original);
        if (repair != null) merged.addAll(repair);
        return Set.copyOf(merged);
    }

    private static String candidateKey(OutfitRecommendationEngine.Candidate candidate) {
        return candidate.items().entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(entry -> entry.getKey() + "=" + entry.getValue().id())
                .collect(java.util.stream.Collectors.joining("|"));
    }

    private static OutfitRecommendationEngine.EngineResult exclude(
            OutfitRecommendationEngine.EngineResult decision, Set<String> exclusions, int limit
    ) {
        if (decision == null || exclusions.isEmpty()) return decision;
        List<OutfitRecommendationEngine.Candidate> candidates = decision.candidates().stream()
                .filter(candidate -> !exclusions.contains(candidateKey(candidate)))
                .limit(Math.max(1, Math.min(limit, FashionRequestedResultCount.MAX_LIMIT)))
                .toList();
        OutfitRecommendationResult.MissingItem missing = candidates.isEmpty() && !decision.candidates().isEmpty()
                ? noMoreCandidates() : decision.missingItem();
        return new OutfitRecommendationEngine.EngineResult(candidates, missing);
    }

    private static OutfitRecommendationRequest expanded(
            OutfitRecommendationRequest request, Set<String> exclusions
    ) {
        if (exclusions.isEmpty()) return request;
        int requested = Math.max(1, request.maxResults());
        int retrievalLimit = Math.min(INTERNAL_CANDIDATE_CAP,
                Math.max(FashionRequestedResultCount.DEFAULT_LIMIT, requested + exclusions.size()));
        if (retrievalLimit <= requested) return request;
        return new OutfitRecommendationRequest(
                request.externalUserId(), request.anchorWardrobeItemId(), request.occasionTags(),
                request.seasonTags(), request.weatherSummary(), request.styleTags(), request.targetTime(),
                retrievalLimit, request.constraints());
    }

    private static OutfitRecommendationResult.MissingItem noMoreCandidates() {
        return new OutfitRecommendationResult.MissingItem(
                "", "个人衣柜里暂时没有与当前结果不同的可靠搭配", 0, 1d);
    }

    public Optional<OutfitRecommendationResult> latest(String externalUserId) {
        return recommendations.latest(externalUserId);
    }

    private static OutfitRecommendationResult.Item resultItem(
            String role, WardrobeItem item, FashionImageAsset image
    ) {
        return new OutfitRecommendationResult.Item(item.id(), role, displayName(item), item.categoryCode(),
                item.colorPrimary(), image.assetVersionId(), image.assetId(), image.version());
    }

    private static String semanticQuery(WardrobeItem anchor, OutfitRecommendationRequest request) {
        List<String> parts = new ArrayList<>();
        add(parts, displayName(anchor));
        add(parts, anchor.parentCategoryCode());
        add(parts, anchor.categoryCode());
        add(parts, anchor.colorPrimary());
        parts.addAll(anchor.styleTags());
        add(parts, anchor.fitCode());
        add(parts, anchor.patternCode());
        parts.addAll(anchor.seasonTags());
        parts.addAll(anchor.occasionTags());
        add(parts, anchor.material());
        parts.addAll(request.styleTags());
        parts.addAll(request.occasionTags());
        parts.addAll(request.seasonTags());
        return String.join(" ", parts);
    }

    private static String summary(List<OutfitRecommendationResult.Item> items) {
        return items.stream().map(OutfitRecommendationService::itemSummary)
                .collect(java.util.stream.Collectors.joining(" + "));
    }

    private static String itemSummary(OutfitRecommendationResult.Item item) {
        String name = safe(item.displayName());
        if (!name.isBlank()) return name;
        return (label(item.colorPrimary()) + label(item.categoryCode())).strip();
    }

    private static String displayName(WardrobeItem item) {
        String value = safe(item.displayName());
        return value.isBlank() ? FashionItemNamer.nameFor(item.categoryCode(), item.colorPrimary(),
                item.attributesJson(), item.fitCode(), item.patternCode()) : value;
    }

    private static String label(String value) {
        return switch (safe(value).toUpperCase(java.util.Locale.ROOT)) {
            case "BLACK" -> "黑色";
            case "WHITE" -> "白色";
            case "GRAY" -> "灰色";
            case "LIGHT_GRAY" -> "浅灰色";
            case "DARK_GRAY" -> "深灰色";
            case "NAVY" -> "藏青色";
            case "DENIM_BLUE" -> "牛仔蓝";
            case "T_SHIRT" -> "T恤";
            case "SHIRT" -> "衬衫";
            case "JACKET" -> "外套";
            case "JEANS" -> "牛仔裤";
            case "STRAIGHT_PANTS" -> "直筒裤";
            default -> safe(value);
        };
    }

    private static void add(List<String> values, String value) {
        String cleaned = safe(value);
        if (!cleaned.isBlank()) values.add(cleaned);
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }

    private static int roleOrder(String role) {
        return switch (safe(role).toUpperCase(java.util.Locale.ROOT)) {
            case "TOP" -> 1;
            case "BOTTOM" -> 2;
            case "OUTERWEAR" -> 3;
            default -> 9;
        };
    }
}
