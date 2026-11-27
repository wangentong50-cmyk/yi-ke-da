package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionExternalCompanionRecommendationResult;
import com.example.ykdsummer.fashion.domain.FashionExternalCompanionRecommendationResult.Option;
import com.example.ykdsummer.fashion.domain.FashionExternalScenarioContext;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.persistence.FashionExternalSelectionRepository.Anchor;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Service;

/**
 * Server-side joint retrieval for an already identified external garment.
 *
 * <p>The anchor is resolved from the current conversation state.  The model
 * may provide scene facts, but it cannot replace the anchor, choose a sibling
 * category, or invent a companion item.</p>
 */
@Service
@ConditionalOnBean(FashionDatasetCandidateService.class)
public class FashionExternalCompanionRecommendationService {
    private com.example.ykdsummer.ai.service.AgentExpertCoordinator experts;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setExperts(com.example.ykdsummer.ai.service.AgentExpertCoordinator value){experts=value;}
    private FashionDecisionEvidenceStore decisions;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setDecisions(FashionDecisionEvidenceStore value){decisions=value;}
    private FashionRecommendationPreferences preferenceInputs;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPreferenceInputs(FashionRecommendationPreferences value) { preferenceInputs = value; }
    private final FashionDatasetCandidateService candidates;
    private final FashionExternalSelectionStore selections;

    public FashionExternalCompanionRecommendationService(
            FashionDatasetCandidateService candidates,
            FashionExternalSelectionStore selections
    ) {
        this.candidates = candidates;
        this.selections = selections;
    }

    public FashionExternalCompanionRecommendationResult recommend(
            String userId,
            String targetCategoryCode,
            FashionExternalScenarioContext scenario,
            int limit
    ) {
        return recommend(userId, targetCategoryCode, scenario, limit, Set.of());
    }

    /** Excludes options already shown by the storefront while retaining the same anchor and target category. */
    public FashionExternalCompanionRecommendationResult recommend(
            String userId, String targetCategoryCode, FashionExternalScenarioContext scenario,
            int limit, Set<String> excludedCandidateCodes
    ) {
        return recommend(userId,targetCategoryCode,scenario,limit,excludedCandidateCodes,
            com.example.ykdsummer.fashion.domain.FashionCompanionFilters.empty());
    }

    public FashionExternalCompanionRecommendationResult recommend(String userId,String targetCategoryCode,
            FashionExternalScenarioContext scenario,int limit,Set<String> excludedCandidateCodes,
            com.example.ykdsummer.fashion.domain.FashionCompanionFilters filters) {
        return recommend(userId,targetCategoryCode,scenario,limit,excludedCandidateCodes,filters,null);
    }
    public FashionExternalCompanionRecommendationResult recommend(String userId,String targetCategoryCode,
            FashionExternalScenarioContext scenario,int limit,Set<String> excludedCandidateCodes,
            com.example.ykdsummer.fashion.domain.FashionCompanionFilters filters,
            List<com.example.ykdsummer.fashion.domain.FashionUserPreference> effectivePreferences) {
        return recommendPool(userId,targetCategoryCode,scenario,limit,excludedCandidateCodes,filters,effectivePreferences,6,true);
    }
    /** Backend-only qualified pool; no selection, no nested experts. All comparison arms share it. */
    public FashionExternalCompanionRecommendationResult qualifiedPool(String userId,String targetCategoryCode,
            FashionExternalScenarioContext scenario,int limit,Set<String> excludedCandidateCodes,
            com.example.ykdsummer.fashion.domain.FashionCompanionFilters filters,
            List<com.example.ykdsummer.fashion.domain.FashionUserPreference> effectivePreferences) {
        return recommendPool(userId,targetCategoryCode,scenario,limit,excludedCandidateCodes,filters,effectivePreferences,30,false);
    }
    private FashionExternalCompanionRecommendationResult recommendPool(String userId,String targetCategoryCode,
            FashionExternalScenarioContext scenario,int limit,Set<String> excludedCandidateCodes,
            com.example.ykdsummer.fashion.domain.FashionCompanionFilters filters,
            List<com.example.ykdsummer.fashion.domain.FashionUserPreference> effectivePreferences,int maximum,boolean review) {
        long started=System.nanoTime();
        FashionExternalScenarioContext safeScenario = scenario == null
                ? new FashionExternalScenarioContext(null, null, null, List.of(), List.of(), List.of(), null)
                : scenario;
        bindRetainedAnchor(userId);
        Anchor anchorState = selections.currentAnchor(userId).orElse(null);
        if (anchorState == null) return empty("", safeScenario, 0, 0);
        FashionExternalCandidate anchor = candidates.findByCandidateCode(anchorState.candidateCode()).orElse(null);
        if (anchor == null) return empty("", safeScenario, 0, 0);

        return recommendForAnchor(userId,anchor,targetCategoryCode,safeScenario,limit,excludedCandidateCodes,filters,effectivePreferences,maximum,review,started);
    }
    /** Explicit frozen anchor: never reads or changes the unrelated current selection. */
    public FashionExternalCompanionRecommendationResult qualifiedPoolForAnchor(String userId,FashionExternalCandidate anchor,String targetCategoryCode,
            FashionExternalScenarioContext scenario,int limit,Set<String> excludedCandidateCodes,
            com.example.ykdsummer.fashion.domain.FashionCompanionFilters filters,List<com.example.ykdsummer.fashion.domain.FashionUserPreference> preferences){
        return recommendForAnchor(userId,anchor,targetCategoryCode,scenario==null?new FashionExternalScenarioContext(null,null,null,List.of(),List.of(),List.of(),null):scenario,
                limit,excludedCandidateCodes,filters,preferences,30,false,System.nanoTime());
    }
    private FashionExternalCompanionRecommendationResult recommendForAnchor(String userId,FashionExternalCandidate anchor,String targetCategoryCode,
            FashionExternalScenarioContext safeScenario,int limit,Set<String> excludedCandidateCodes,
            com.example.ykdsummer.fashion.domain.FashionCompanionFilters filters,List<com.example.ykdsummer.fashion.domain.FashionUserPreference> effectivePreferences,
            int maximum,boolean review,long started){
        String target = normalizeCategory(targetCategoryCode);
        if (target.isBlank()) target = inferredCompanionCategory(anchor.categoryCode());
        if (target.isBlank()) return emptyAnchor(anchor, safeScenario, "", 0, 0);

        String semanticQuery = semanticQuery(anchor, target, safeScenario);
        int boundedLimit = Math.max(1, Math.min(limit <= 0 ? 3 : limit, maximum));
        // The companion role is the only hard condition here.  Season, scene,
        // style and weather tags are deliberately kept in the semantic query
        // and soft rerank: imported tags are sparse and inconsistent across
        // historical Looks, so making them exact filters can erase all valid
        // candidates even when the vector page is healthy.
        var hard=filters==null?com.example.ykdsummer.fashion.domain.FashionCompanionFilters.empty():filters;
        FashionProductSearch request = new FashionProductSearch(
                "", target, hard.color(),hard.style(),null,null,hard.fit(),null,null,Math.max(20,boundedLimit));
        var preferences = effectivePreferences!=null?effectivePreferences:preferenceInputs == null ? List.<com.example.ykdsummer.fashion.domain.FashionUserPreference>of()
                : preferenceInputs.forUser(userId);
        Set<String> feedbackExcluded=preferenceInputs==null?Set.of():preferenceInputs.excludedForUser(userId);
        FashionDatasetSearchResult retrieved;
        // The lower-level search is only a retrieval stage. Review the qualified companion pool once,
        // after supplements, preferences and exclusions, with the actual retained garment attached.
        try(var suppressed=com.example.ykdsummer.ai.orchestration.AgentExpertContext.suspend()) {
            retrieved = preferences.isEmpty() ? candidates.searchWithSemanticQuery(request, semanticQuery)
                    : candidates.searchWithSemanticQuery(request, semanticQuery, preferences);
        }

        Map<String, CandidateWithEvidence> pool = new LinkedHashMap<>();
        for (FashionExternalCandidate companion : VisualRecommendationContext.active()
                ? candidates.findPolicyAllowedBySourceLookId(anchor.sourceLookId()) : candidates.findBySourceLookId(anchor.sourceLookId())) {
            if (isCompanion(companion, anchor, target)) {
                pool.putIfAbsent(companion.candidateCode(), new CandidateWithEvidence(companion, true));
            }
        }
        if (retrieved != null) {
            for (FashionExternalCandidate companion : retrieved.candidates()) {
                if (isCompanion(companion, anchor, target)) {
                    pool.merge(companion.candidateCode(), new CandidateWithEvidence(companion, false),
                            (existing, retrievedValue) -> new CandidateWithEvidence(retrievedValue.candidate(), existing.sameLook()));
                }
            }
        }

        var hardAllowed = pool.values().stream().filter(value -> hard.accepts(value.candidate())).toList();
        var preferenceAllowed = hardAllowed.stream()
                // Same-look supplements must obey the same hard negative preferences as vector hits.
                .filter(value -> preferences.stream().noneMatch(p -> "NEGATIVE".equals(p.polarity())
                    && !FashionRecommendationPreferences.isSoftNegative(p) && !VisualRecommendationContext.overridden(p)
                    && FashionRecommendationPreferences.matches(value.candidate(),p)))
                .filter(value -> !feedbackExcluded.contains(value.candidate().candidateCode()))
                .toList();
        var unseenAllowed = preferenceAllowed.stream().filter(value -> excludedCandidateCodes == null
                        || !excludedCandidateCodes.contains(value.candidate().candidateCode())).toList();
        List<Option> options = unseenAllowed.stream()
                .map(value -> preferenceOption(option(value, anchor, safeScenario), preferences))
                .sorted(Comparator.comparing(Option::candidate,com.example.ykdsummer.fashion.domain.FashionColorMatch.ordering()).thenComparing(Comparator.comparing(Option::score).reversed())
                        .thenComparing(value -> value.candidate().candidateCode()))
                .limit(boundedLimit)
                .toList();
        List<Option> ranked = renumber(options);
        var intent=com.example.ykdsummer.ai.orchestration.AgentExpertContext.current();
        if(review&&experts!=null&&intent!=null&&AgentExpertEvidence.verifiable(List.of(anchor))
                &&AgentExpertEvidence.verifiable(ranked.stream().map(Option::candidate).toList())) {
            var excluded=new java.util.HashSet<>(feedbackExcluded);
            if(excludedCandidateCodes!=null)excluded.addAll(excludedCandidateCodes);
            var evaluated=experts.evaluate(experts.request(userId,"","GATEWAY_COMPANION",intent,
                ranked.stream().map(o->AgentExpertEvidence.fact(o.candidate())).toList(),
                AgentExpertEvidence.fact(anchor),excluded,boundedLimit));
            var byId=new LinkedHashMap<String,Option>();ranked.forEach(o->byId.put(o.candidate().candidateCode(),o));
            if(evaluated.candidateIds().size()==ranked.size()&&new java.util.HashSet<>(evaluated.candidateIds()).equals(byId.keySet()))
                ranked=renumber(evaluated.candidateIds().stream().map(byId::get)
                    .sorted(Comparator.comparing(Option::candidate,com.example.ykdsummer.fashion.domain.FashionColorMatch.ordering())).toList());
        }
        if(decisions!=null)decisions.record("CANDIDATE_FUNNEL",java.util.Map.of(
            "contractVersion","companion-funnel-v1","poolCount",pool.size(),"hardMatched",hardAllowed.size(),
            "preferenceMatched",preferenceAllowed.size(),"qualifiedCount",unseenAllowed.size(),
            "shownExcludedCount",preferenceAllowed.size()-unseenAllowed.size(),"eligibleCount",ranked.size(),
            "selected",ranked.stream().map(o->o.candidate().candidateCode()).toList()),0,ranked.size());
        if(decisions!=null)decisions.record("COMPANION_RANK",java.util.Map.of("anchorCode",anchor.candidateCode(),
            "anchorAssetId",anchor.imageAssetId(),"anchorVersion",anchor.imageAssetVersion(),"targetSlot",target,
            "scenario",safeScenario,"excludedCount",excludedCandidateCodes==null?0:excludedCandidateCodes.size(),
            "rankingVersion","compatibility-heuristic-v1-scoped-preferences", "selected",ranked),
            (System.nanoTime()-started)/1_000_000,ranked.size());
        String recommendationId = UUID.randomUUID().toString();
        return new FashionExternalCompanionRecommendationResult(
                recommendationId, anchor, target, safeScenario, semanticQuery, ranked,
                retrieved == null ? 0 : retrieved.semanticHits(), retrieved == null ? 0 : retrieved.hardMatched(),
                retrieved == null ? List.of() : retrieved.structuredScans());
    }

    /** A validated reference may retain an earlier selected garment despite a newer candidate page. */
    private void bindRetainedAnchor(String userId){
        var plan=com.example.ykdsummer.ai.orchestration.AgentSessionContext.currentRoutePlan();
        if(plan==null||!com.example.ykdsummer.ai.orchestration.RetainedGarmentContext.available()
                ||!plan.selectedTools().contains("recommend_external_companion_garments"))return;
        var refs=plan.references().stream().filter(r->r.type().equals("EXTERNAL_CANDIDATE")).toList();
        if(refs.isEmpty())return; // Existing explicit-quote and guide anchors remain supported.
        if(refs.size()!=1||!com.example.ykdsummer.ai.orchestration.RetainedGarmentContext.matches(userId,refs.getFirst()))
            throw new IllegalArgumentException("搭配检索需要唯一且已验证的已选衣物锚点");
        var ref=refs.getFirst();
        var frozen=com.example.ykdsummer.ai.orchestration.RetainedGarmentContext.current().garments().stream()
            .filter(c->c.candidateCode().equals(ref.id())).findFirst().orElseThrow();
        var anchor=candidates.findByCandidateCode(ref.id()).filter(c->c.imageAssetId().equals(ref.assetId())
            &&c.imageAssetVersion()==ref.version()&&c.imageSha256().equals(frozen.imageSha256())).orElseThrow(
                ()->new IllegalArgumentException("保留衣物版本已变化，请重新选择原单品"));
        var previous=selections.currentAnchor(userId).orElse(null);
        if(previous!=null&&previous.candidateCode().equals(anchor.candidateCode())&&previous.imageAssetId().equals(anchor.imageAssetId())
                &&previous.imageAssetVersion()==anchor.imageAssetVersion())return;
        var now=java.time.Instant.now();
        selections.selectAnchor(userId,new com.example.ykdsummer.fashion.persistence.FashionSentArtifactBindingRepository.FashionSentArtifactBinding(
            "EXTERNAL_CANDIDATE",anchor.candidateCode(),anchor.sourceLookCode(),anchor.sourceLookId(),anchor.sourceItemIndex(),
            anchor.imageSha256(),anchor.imageAssetId(),anchor.imageAssetVersion(),0,now,now.plusSeconds(1800)));
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("RETAINED_COMPANION_ANCHOR_BOUND",Map.of("candidateId",ref.id(),"assetId",ref.assetId(),"version",ref.version()));
    }
    private static Option option(CandidateWithEvidence value, FashionExternalCandidate anchor,
            FashionExternalScenarioContext scenario) {
        FashionExternalCandidate candidate = value.candidate();
        double semantic = candidate.hasSemanticScore() ? clamp(candidate.relevanceScore()) : 0d;
        double scenarioFit = scenarioFit(candidate, scenario);
        double styleFit = overlapScore(anchor.styleTags(), candidate.styleTags());
        double colorFit = colorCompatibility(anchor.colorPrimary(), candidate.colorPrimary());
        double score = .30d * (value.sameLook() ? 1d : 0d)
                + .30d * semantic + .20d * scenarioFit + .10d * styleFit + .10d * colorFit;
        List<String> evidence = new ArrayList<>();
        if (value.sameLook()) evidence.add("来自同一参考图片的搭配线索，尚未经人工评价");
        if (candidate.hasSemanticScore()) evidence.add("外部候选语义向量召回");
        if (scenarioFit > 0d) evidence.add("符合已提供的季节/场景条件");
        if (styleFit > 0d) evidence.add("与引用单品风格相近");
        return new Option(0, candidate, score, value.sameLook(), evidence);
    }

    private static Option preferenceOption(Option original,
            List<com.example.ykdsummer.fashion.domain.FashionUserPreference> preferences) {
        if (preferences.isEmpty()) return original;
        double adjustment = FashionRecommendationPreferences.adjustment(original.candidate(), preferences);
        List<String> evidence = new ArrayList<>(original.evidence());
        if (adjustment != 0) evidence.add(adjustment > 0 ? "符合已明确的穿搭偏好" : "已按明确的不喜欢反馈降低排序");
        return new Option(original.rank(), original.candidate(), original.score() + adjustment,
                original.sameLookEvidence(), evidence);
    }

    private static List<Option> renumber(List<Option> options) {
        List<Option> result = new ArrayList<>();
        for (int i = 0; i < options.size(); i++) {
            Option option = options.get(i);
            result.add(new Option(i + 1, option.candidate(), option.score(), option.sameLookEvidence(), option.evidence()));
        }
        return List.copyOf(result);
    }

    private static boolean isCompanion(FashionExternalCandidate candidate, FashionExternalCandidate anchor,
            String targetCategory) {
        return candidate != null && anchor != null
                && !candidate.candidateCode().equalsIgnoreCase(anchor.candidateCode())
                && categoryMatches(candidate, targetCategory);
    }

    private static boolean categoryMatches(FashionExternalCandidate candidate, String target) {
        String wanted = token(target);
        String parent = token(candidate.categoryCode());
        String sub = token(candidate.subCategoryCode());
        if ("TOP".equals(wanted)) return "TOP".equals(parent);
        if ("BOTTOM".equals(wanted)) return "BOTTOM".equals(parent);
        if ("OUTERWEAR".equals(wanted)) return "OUTERWEAR".equals(parent);
        return wanted.equals(parent) || wanted.equals(sub);
    }

    private static boolean matchesScenario(FashionExternalCandidate candidate,
            FashionExternalScenarioContext scenario) {
        return (scenario.seasonTags().isEmpty() || overlaps(scenario.seasonTags(), candidate.seasonTags()))
                && (scenario.occasionTags().isEmpty() || overlaps(scenario.occasionTags(), candidate.occasionTags()))
                && (scenario.styleTags().isEmpty() || overlaps(scenario.styleTags(), candidate.styleTags()))
                && (scenario.fitCode().isBlank() || token(scenario.fitCode()).equals(token(candidate.fitCode())));
    }

    private static double scenarioFit(FashionExternalCandidate candidate,
            FashionExternalScenarioContext scenario) {
        int total = 0;
        int matched = 0;
        if (!scenario.seasonTags().isEmpty()) {
            total++;
            if (overlaps(scenario.seasonTags(), candidate.seasonTags())) matched++;
        }
        if (!scenario.occasionTags().isEmpty()) {
            total++;
            if (overlaps(scenario.occasionTags(), candidate.occasionTags())) matched++;
        }
        if (!scenario.styleTags().isEmpty()) {
            total++;
            if (overlaps(scenario.styleTags(), candidate.styleTags())) matched++;
        }
        return total == 0 ? .5d : (double) matched / total;
    }

    private static double overlapScore(List<String> left, List<String> right) {
        if (left == null || left.isEmpty() || right == null || right.isEmpty()) return 0d;
        return overlaps(left, right) ? 1d : 0d;
    }

    private static boolean overlaps(List<String> left, List<String> right) {
        for (String value : left) {
            for (String other : right) {
                if (token(value).equals(token(other)) || normalizedTag(value).equals(normalizedTag(other))) return true;
            }
        }
        return false;
    }

    private static double colorCompatibility(String anchor, String companion) {
        String left = token(anchor);
        String right = token(companion);
        if (left.equals("UNKNOWN") || right.equals("UNKNOWN")) return .5d;
        if (left.equals(right)) return .35d;
        if (SetLike.neutral(left) || SetLike.neutral(right)) return 1d;
        if ((left.equals("BLUE") || left.equals("NAVY")) && (right.equals("WHITE") || right.equals("BEIGE") || right.equals("KHAKI"))) return 1d;
        if ((right.equals("BLUE") || right.equals("NAVY")) && (left.equals("WHITE") || left.equals("BEIGE") || left.equals("KHAKI"))) return 1d;
        return .5d;
    }

    private static String semanticQuery(FashionExternalCandidate anchor, String target,
            FashionExternalScenarioContext scenario) {
        List<String> parts = new ArrayList<>();
        parts.add("与" + safe(anchor.displayName()) + "搭配");
        add(parts, "锚点颜色 " + safe(anchor.colorPrimary()));
        add(parts, "锚点风格 " + String.join("、", anchor.styleTags()));
        add(parts, "锚点版型 " + safe(anchor.fitCode()));
        add(parts, "寻找" + targetHint(target));
        add(parts, scenario.city());
        add(parts, scenario.targetTime());
        add(parts, scenario.weatherSummary());
        add(parts, String.join("、", scenario.occasionTags()));
        add(parts, String.join("、", scenario.seasonTags()));
        add(parts, String.join("、", scenario.styleTags()));
        add(parts, scenario.fitCode());
        return String.join("，", parts);
    }

    private static String targetHint(String target) {
        return switch (token(target)) {
            case "TOP" -> "上衣";
            case "BOTTOM" -> "下装";
            case "OUTERWEAR" -> "外套";
            default -> target;
        };
    }

    private static String inferredCompanionCategory(String category) {
        return switch (token(category)) {
            case "TOP", "OUTERWEAR" -> "BOTTOM";
            case "BOTTOM" -> "TOP";
            default -> "";
        };
    }

    private static String normalizeCategory(String value) {
        String raw = safe(value).toUpperCase(Locale.ROOT);
        return switch (raw) {
            case "上衣", "上装", "TOP", "TOPS" -> "TOP";
            case "下装", "裤子", "长裤", "BOTTOM", "BOTTOMS", "PANTS" -> "BOTTOM";
            case "外套", "夹克", "OUTERWEAR", "JACKET" -> "OUTERWEAR";
            default -> raw;
        };
    }

    private static String normalizedTag(String value) {
        String raw = safe(value).toUpperCase(Locale.ROOT);
        return switch (raw) {
            case "春夏", "夏装", "夏季", "SUMMER" -> "SUMMER";
            case "春秋", "春季", "秋季", "SPRING", "AUTUMN", "FALL" -> "SPRING_AUTUMN";
            case "通勤", "COMMUTE" -> "COMMUTING";
            case "出游", "出行", "旅行", "TRAVEL" -> "TRAVEL";
            default -> raw;
        };
    }

    private static String first(List<String> values) {
        return values == null || values.isEmpty() ? null : values.getFirst();
    }

    private static void add(List<String> values, String value) {
        String safe = safe(value);
        if (!safe.isBlank()) values.add(safe);
    }

    private static double clamp(double value) {
        return Math.max(0d, Math.min(1d, value));
    }

    private static String token(String value) {
        return safe(value).toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').replace('\n', ' ').strip();
    }

    private static FashionExternalCompanionRecommendationResult empty(
            String target, FashionExternalScenarioContext scenario, int semanticHits, int hardMatched) {
        return new FashionExternalCompanionRecommendationResult(
                "", null, target, scenario, "", List.of(), semanticHits, hardMatched);
    }

    private static FashionExternalCompanionRecommendationResult emptyAnchor(
            FashionExternalCandidate anchor, FashionExternalScenarioContext scenario, String target,
            int semanticHits, int hardMatched) {
        return new FashionExternalCompanionRecommendationResult(
                "", anchor, target, scenario, "", List.of(), semanticHits, hardMatched);
    }

    private record CandidateWithEvidence(FashionExternalCandidate candidate, boolean sameLook) { }

    private static final class SetLike {
        private static final java.util.Set<String> NEUTRALS = java.util.Set.of(
                "BLACK", "WHITE", "GRAY", "LIGHT_GRAY", "DARK_GRAY", "BEIGE", "KHAKI", "BROWN", "NAVY");

        private static boolean neutral(String value) {
            return NEUTRALS.contains(value);
        }
    }
}
