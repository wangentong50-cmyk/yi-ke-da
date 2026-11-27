package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionExternalScenarioContext;
import com.example.ykdsummer.fashion.domain.FashionImageAsset;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.domain.FashionRequestedResultCount;
import com.example.ykdsummer.fashion.domain.SemanticWardrobeMatch;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Service;

/** Joint semantic retrieval for PERSONAL→EXTERNAL and EXTERNAL→PERSONAL outfit pairs. */
@Service
@ConditionalOnBean({FashionDatasetCandidateService.class, FashionSemanticSearchService.class})
public class FashionCrossSourceCompanionService {
    public static final String PERSONAL = "PERSONAL_WARDROBE";
    public static final String EXTERNAL = "EXTERNAL_CANDIDATE";

    private final FashionCoreService wardrobe;
    private final FashionSemanticSearchService wardrobeSemantic;
    private final FashionDatasetCandidateService external;
    private final FashionExternalSelectionStore externalSelections;

    public FashionCrossSourceCompanionService(
            FashionCoreService wardrobe,
            FashionSemanticSearchService wardrobeSemantic,
            FashionDatasetCandidateService external,
            FashionExternalSelectionStore externalSelections
    ) {
        this.wardrobe = wardrobe;
        this.wardrobeSemantic = wardrobeSemantic;
        this.external = external;
        this.externalSelections = externalSelections;
    }

    public Result recommend(
            String userId,
            String anchorScope,
            String targetScope,
            Long wardrobeItemId,
            String targetCategoryCode,
            FashionExternalScenarioContext scenario,
            int limit
    ) {
        return recommend(userId, anchorScope, targetScope, wardrobeItemId,
                targetCategoryCode, scenario, limit, Set.of());
    }

    public Result recommend(
            String userId,
            String anchorScope,
            String targetScope,
            Long wardrobeItemId,
            String targetCategoryCode,
            FashionExternalScenarioContext scenario,
            int limit,
            Set<String> excludedOptionKeys
    ) {
        String from = scope(anchorScope);
        String to = scope(targetScope);
        if (from.equals(to)) {
            throw new IllegalArgumentException("Cross-source retrieval requires different anchor and target scopes");
        }
        int bounded = Math.max(1, Math.min(
                limit <= 0 ? FashionRequestedResultCount.DEFAULT_LIMIT : limit,
                FashionRequestedResultCount.MAX_LIMIT));
        FashionExternalScenarioContext facts = scenario == null
                ? new FashionExternalScenarioContext(null, null, null, List.of(), List.of(), List.of(), null)
                : scenario;
        Set<String> exclusions = excludedOptionKeys == null ? Set.of() : Set.copyOf(excludedOptionKeys);
        return PERSONAL.equals(from)
                ? personalToExternal(userId, wardrobeItemId, targetCategoryCode, facts, bounded, exclusions)
                : externalToPersonal(userId, targetCategoryCode, facts, bounded, exclusions);
    }

    private Result personalToExternal(
            String userId, Long wardrobeItemId, String requestedTarget,
            FashionExternalScenarioContext scenario, int limit, Set<String> exclusions
    ) {
        if (wardrobeItemId == null || wardrobeItemId <= 0) {
            throw new IllegalArgumentException("A personal wardrobe anchor is required");
        }
        WardrobeItem anchor = wardrobe.ownedWardrobeItem(userId, wardrobeItemId)
                .orElseThrow(() -> new IllegalArgumentException("The wardrobe anchor is not available"));
        FashionImageAsset anchorImage = wardrobe.primaryWardrobeImage(userId, anchor.id())
                .orElseThrow(() -> new IllegalArgumentException("The wardrobe anchor has no image"));
        String target = targetRole(requestedTarget, role(anchor));
        String query = semanticQuery(anchor.displayName(), anchor.colorPrimary(), anchor.styleTags(),
                anchor.fitCode(), target, scenario);
        FashionProductSearch request = new FashionProductSearch(
                "", target, null, null, null, null, null, null, null, Math.max(9, limit * 4));
        FashionDatasetSearchResult retrieved = external.searchWithSemanticQuery(request, query);
        List<FashionSelectedOutfitStore.Option> options = new ArrayList<>();
        Set<String> seenCandidateIdentities = new HashSet<>();
        for (FashionExternalCandidate candidate : retrieved.candidates()) {
            if (options.size() >= limit) break;
            if (external.image(candidate).isEmpty()) continue;
            if (!seenCandidateIdentities.add(candidateIdentity(candidate))) continue;
            FashionSelectedOutfitStore.Garment anchorRef = wardrobeGarment(userId, anchor, anchorImage);
            FashionSelectedOutfitStore.Garment companion = externalGarment(candidate);
            FashionSelectedOutfitStore.Option option = new FashionSelectedOutfitStore.Option(
                    options.size() + 1, List.of(anchorRef, companion),
                    summary(anchorRef, companion), candidate.retrievalChannel(),
                    List.of(candidate.hasSemanticScore()
                            ? "外部候选由 Qdrant 语义向量召回"
                            : "语义服务不可用时的结构化降级",
                            "目标类别保持为 " + target));
            if (exclusions.contains(FashionSelectedOutfitStore.identityKey(option))) continue;
            options.add(option);
        }
        options = disambiguateCompanionNames(options, EXTERNAL);
        return new Result(UUID.randomUUID().toString(), PERSONAL + "_TO_" + EXTERNAL,
                query, retrieved.semanticAvailable(), retrieved.semanticHits(), retrieved.hardMatched(), options);
    }

    private Result externalToPersonal(
            String userId, String requestedTarget, FashionExternalScenarioContext scenario,
            int limit, Set<String> exclusions
    ) {
        var anchorState = externalSelections.currentAnchor(userId)
                .orElseThrow(() -> new IllegalArgumentException("An external image anchor is required"));
        FashionExternalCandidate anchor = external.findByCandidateCode(anchorState.candidateCode())
                .orElseThrow(() -> new IllegalArgumentException("The external anchor is not available"));
        String target = targetRole(requestedTarget, role(anchor.categoryCode()));
        String query = semanticQuery(anchor.displayName(), anchor.colorPrimary(), anchor.styleTags(),
                anchor.fitCode(), target, scenario);
        WardrobeSearchCriteria criteria = WardrobeSearchCriteria.from(
                target, null, List.of(), null, null, List.of(), List.of(), null);
        List<SemanticWardrobeMatch> matches = wardrobeSemantic.search(userId, query, criteria, Math.max(9, limit * 4));
        List<FashionSelectedOutfitStore.Option> options = new ArrayList<>();
        Set<String> seenWardrobeIdentities = new HashSet<>();
        for (SemanticWardrobeMatch match : matches.stream()
                .sorted(Comparator.comparingDouble(SemanticWardrobeMatch::score).reversed()).toList()) {
            if (options.size() >= limit) break;
            WardrobeItem item = match.item();
            if (item == null || !seenWardrobeIdentities.add(Long.toString(item.id()))) continue;
            Optional<FashionImageAsset> image = wardrobe.primaryWardrobeImage(userId, item.id());
            if (image.isEmpty()) continue;
            FashionSelectedOutfitStore.Garment anchorRef = externalGarment(anchor);
            FashionSelectedOutfitStore.Garment companion = wardrobeGarment(userId, item, image.orElseThrow());
            FashionSelectedOutfitStore.Option option = new FashionSelectedOutfitStore.Option(
                    options.size() + 1, List.of(anchorRef, companion),
                    summary(anchorRef, companion), match.score() >= 0d ? "SEMANTIC_VECTOR" : "STRUCTURED_FALLBACK",
                    List.of(match.score() >= 0d
                                    ? "个人衣橱由当前用户隔离的 Qdrant 向量召回"
                                    : "个人向量服务不可用时的 MySQL 结构化降级",
                            "目标类别保持为 " + target));
            if (exclusions.contains(FashionSelectedOutfitStore.identityKey(option))) continue;
            options.add(option);
        }
        options = disambiguateCompanionNames(options, PERSONAL);
        long vectorHits = matches.stream().filter(match -> match.score() >= 0d).count();
        return new Result(UUID.randomUUID().toString(), EXTERNAL + "_TO_" + PERSONAL,
                query, vectorHits > 0, (int) vectorHits, options.size(), options);
    }

    private static FashionSelectedOutfitStore.Garment wardrobeGarment(
            String userId, WardrobeItem item, FashionImageAsset image
    ) {
        return new FashionSelectedOutfitStore.Garment(
                PERSONAL, item.id(), "", display(item), role(item), item.categoryCode(),
                item.colorPrimary(), userId, image.assetId(), image.version());
    }

    public static FashionSelectedOutfitStore.Garment externalGarment(FashionExternalCandidate candidate) {
        return new FashionSelectedOutfitStore.Garment(
                EXTERNAL, 0, candidate.candidateCode(), candidate.displayName(), role(candidate.categoryCode()),
                candidate.subCategoryCode(), candidate.colorPrimary(),
                FashionReferenceImportService.PUBLIC_ASSET_OWNER,
                candidate.imageAssetId(), candidate.imageAssetVersion());
    }

    private static String summary(
            FashionSelectedOutfitStore.Garment left,
            FashionSelectedOutfitStore.Garment right
    ) {
        return left.displayName() + " + " + right.displayName();
    }

    /**
     * Same display names are common in the imported reference data. They must
     * not make distinct image candidates look like duplicated recommendations.
     * Only the changing companion garment is disambiguated; the anchor keeps
     * its original user-facing name.
     */
    private static List<FashionSelectedOutfitStore.Option> disambiguateCompanionNames(
            List<FashionSelectedOutfitStore.Option> options, String companionScope) {
        if (options == null || options.size() < 2) return options == null ? List.of() : List.copyOf(options);
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (FashionSelectedOutfitStore.Option option : options) {
            option.garments().stream()
                    .filter(garment -> companionScope.equalsIgnoreCase(garment.scope()))
                    .map(FashionSelectedOutfitStore.Garment::displayName)
                    .map(FashionCrossSourceCompanionService::nameKey)
                    .filter(value -> !value.isBlank())
                    .forEach(key -> counts.merge(key, 1, Integer::sum));
        }
        if (counts.values().stream().noneMatch(value -> value > 1)) return List.copyOf(options);
        List<FashionSelectedOutfitStore.Option> result = new ArrayList<>();
        for (FashionSelectedOutfitStore.Option option : options) {
            List<FashionSelectedOutfitStore.Garment> garments = option.garments().stream()
                    .map(garment -> {
                        String key = nameKey(garment.displayName());
                        if (!companionScope.equalsIgnoreCase(garment.scope())
                                || counts.getOrDefault(key, 0) < 2) return garment;
                        return new FashionSelectedOutfitStore.Garment(
                                garment.scope(), garment.wardrobeItemId(), garment.candidateCode(),
                                garment.displayName() + "（候选" + option.rank() + "）",
                                garment.role(), garment.categoryCode(), garment.colorPrimary(),
                                garment.assetOwner(), garment.assetId(), garment.assetVersion());
                    })
                    .toList();
            result.add(new FashionSelectedOutfitStore.Option(
                    option.rank(), garments, summary(garments.getFirst(), garments.getLast()),
                    option.retrievalChannel(), option.evidence()));
        }
        return List.copyOf(result);
    }

    private static String candidateIdentity(FashionExternalCandidate candidate) {
        String code = safe(candidate.candidateCode()).toUpperCase(Locale.ROOT);
        if (!code.isBlank()) return "CODE:" + code;
        String asset = safe(candidate.imageAssetId()) + ":" + candidate.imageAssetVersion();
        return "ASSET:" + asset;
    }

    private static String nameKey(String value) {
        return safe(value).replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private static String semanticQuery(
            String displayName, String color, List<String> styles, String fit,
            String target, FashionExternalScenarioContext scenario
    ) {
        List<String> parts = new ArrayList<>();
        add(parts, "与" + safe(displayName) + "搭配");
        add(parts, "锚点颜色 " + safe(color));
        add(parts, "锚点风格 " + String.join("、", styles == null ? List.of() : styles));
        add(parts, "锚点版型 " + safe(fit));
        add(parts, "寻找" + ("TOP".equals(target) ? "上衣" : "下装"));
        add(parts, scenario.city());
        add(parts, scenario.targetTime());
        add(parts, scenario.weatherSummary());
        add(parts, String.join("、", scenario.occasionTags()));
        add(parts, String.join("、", scenario.seasonTags()));
        add(parts, String.join("、", scenario.styleTags()));
        return String.join("，", parts);
    }

    private static String targetRole(String requested, String anchorRole) {
        String target = role(requested);
        if (!target.isBlank()) return target;
        return "BOTTOM".equals(anchorRole) ? "TOP" : "BOTTOM";
    }

    private static String role(WardrobeItem item) {
        String parent = role(item.parentCategoryCode());
        return parent.isBlank() ? role(item.categoryCode()) : parent;
    }

    private static String role(String value) {
        String token = safe(value).toUpperCase(Locale.ROOT);
        if (token.contains("BOTTOM") || token.contains("PANTS") || token.contains("JEANS")
                || token.contains("SKIRT") || token.contains("SHORTS") || token.contains("裤")) return "BOTTOM";
        if (token.contains("TOP") || token.contains("SHIRT") || token.contains("KNIT")
                || token.contains("POLO") || token.contains("上衣") || token.contains("上装")) return "TOP";
        if (token.contains("OUTER") || token.contains("JACKET") || token.contains("COAT")
                || token.contains("外套") || token.contains("夹克")) return "OUTERWEAR";
        return "";
    }

    private static String scope(String value) {
        String token = safe(value).toUpperCase(Locale.ROOT);
        if (token.equals(PERSONAL) || token.equals("个人衣柜") || token.equals("衣柜")) return PERSONAL;
        if (token.equals(EXTERNAL) || token.equals("外部") || token.equals("公开") || token.equals("公共")) return EXTERNAL;
        throw new IllegalArgumentException("Unsupported fashion source scope");
    }

    private static String display(WardrobeItem item) {
        String name = safe(item.displayName());
        return name.isBlank() ? FashionItemNamer.nameFor(item.categoryCode(), item.colorPrimary(),
                item.attributesJson(), item.fitCode(), item.patternCode()) : name;
    }

    private static void add(List<String> values, String value) {
        String clean = safe(value);
        if (!clean.isBlank()) values.add(clean);
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').replace('\n', ' ').strip();
    }

    public record Result(
            String recommendationId,
            String mode,
            String semanticQuery,
            boolean semanticAvailable,
            int vectorHits,
            int hardMatched,
            List<FashionSelectedOutfitStore.Option> options
    ) {
        public Result {
            recommendationId = safe(recommendationId);
            mode = safe(mode);
            semanticQuery = safe(semanticQuery);
            vectorHits = Math.max(0, vectorHits);
            hardMatched = Math.max(0, hardMatched);
            options = options == null ? List.of() : List.copyOf(options);
        }
    }
}
