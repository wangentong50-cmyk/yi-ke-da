package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionUserPreference;
import com.example.ykdsummer.fashion.domain.FashionPreferenceScope;
import com.example.ykdsummer.fashion.domain.FashionAttributeNormalizer;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.domain.FashionQueryIntentResolver;
import com.example.ykdsummer.fashion.domain.FashionQueryPredicate;
import com.example.ykdsummer.fashion.domain.FashionReferenceGarment;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import com.example.ykdsummer.fashion.domain.FashionResolvedSearch;
import com.example.ykdsummer.fashion.domain.FashionSearchRelaxations;
import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import com.example.ykdsummer.fashion.domain.SemanticReferenceGarmentMatch;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Service;

/**
 * Exposes accepted clean-dataset garments as product-like visual candidates.
 * The candidates remain in the public reference boundary and are never copied
 * into a user's wardrobe or the price-bearing product table.
 */
@Service
@ConditionalOnBean(FashionReferenceService.class)
public class FashionDatasetCandidateService {
    private FashionDatasetSearchResult alternativeSearch(FashionProductSearch request,String query,List<FashionUserPreference> preferences,
            Set<String> excluded,String knowledge,List<EffectiveColorPolicy> branches){
        int wanted=Math.max(1,Math.min(request.limit()==null?6:request.limit(),20));
        var results=new ArrayList<FashionDatasetSearchResult>();var scans=new ArrayList<com.example.ykdsummer.fashion.domain.FashionStructuredSearchScan>();
        for(int i=0;i<branches.size();i++){
            var budget=com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder.current().orElse(null);
            if(budget!=null&&budget.remainingTimeMillis()<=0){scans.add(new com.example.ykdsummer.fashion.domain.FashionStructuredSearchScan("TIME_LIMIT",0,0,0));break;}
            var branch=branches.get(i);String color=branch.searchColor(request.categoryCode());
            var input=new FashionProductSearch(request.keyword(),request.categoryCode(),color,request.styleTag(),request.seasonTag(),request.occasionTag(),request.fitCode(),request.minPrice(),request.maxPrice(),wanted,request.exclusions(),request.allowedRelaxations());
            try(var scope=EffectiveColorContext.narrow(branch)){
                var result=searchWithDiagnostics(input,query,preferences,false,excluded,knowledge);results.add(result);
                com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("COLOR_BRANCH_RETRIEVAL",Map.of("branch",i+1,"branchCount",branches.size(),"category",request.categoryCode(),"conditions",branch.constraints(),"effectiveQuery",input,"returned",result.candidates().size(),"scanLimited",result.structuredBudgetLimited()));
            }
        }
        var candidates=new LinkedHashMap<String,FashionExternalCandidate>();
        var ordered=results.stream().flatMap(r->r.candidates().stream()).sorted(java.util.Comparator.comparingInt((FashionExternalCandidate c)->c.colorMatch().priority()).thenComparing(java.util.Comparator.comparingDouble(FashionExternalCandidate::relevanceScore).reversed())).toList();
        for(var c:ordered)candidates.putIfAbsent(c.candidateCode(),c);
        results.forEach(r->scans.addAll(r.structuredScans()));
        var balanced=FashionColorAlternativeSelection.merge(results.stream().map(FashionDatasetSearchResult::candidates).toList(),wanted);
        var merged=new FashionDatasetSearchResult(balanced,query,"ANY_OF "+request.categoryCode(),
            results.stream().mapToInt(FashionDatasetSearchResult::semanticHits).sum(),results.stream().mapToInt(FashionDatasetSearchResult::semanticHardMatched).sum(),
            results.stream().mapToInt(FashionDatasetSearchResult::structuredPoolHits).sum(),results.stream().mapToInt(FashionDatasetSearchResult::hardMatched).sum(),
            results.stream().mapToInt(FashionDatasetSearchResult::criteriaRejected).sum(),results.stream().mapToInt(FashionDatasetSearchResult::categoryRejected).sum(),
            results.stream().anyMatch(FashionDatasetSearchResult::usedStructuredPool),results.stream().flatMap(r->r.retrievalEvidence().stream()).toList(),results.stream().anyMatch(FashionDatasetSearchResult::semanticAvailable),
            results.stream().mapToInt(FashionDatasetSearchResult::relaxedMatched).sum(),results.stream().flatMap(r->r.appliedRelaxations().stream()).collect(java.util.stream.Collectors.toSet()),
            results.stream().flatMap(r->r.conflicts().stream()).distinct().toList(),scans);
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("COLOR_ALTERNATIVES_MERGED",Map.of("category",request.categoryCode(),"branches",results.size(),"unique",candidates.size(),"returned",merged.candidates().stream().map(FashionExternalCandidate::candidateCode).toList(),"complete",!merged.structuredBudgetLimited()));
        return merged;
    }

    private static final Logger log = LoggerFactory.getLogger(FashionDatasetCandidateService.class);
    private static final Set<String> TOP_SUBCATEGORIES = Set.of(
            "T_SHIRT", "SHIRT", "BLOUSE", "KNITWEAR", "SWEATER", "POLO", "POLO_SHIRT", "KNIT_TOP",
            "CARDIGAN", "HOODIE", "SWEATSHIRT", "VEST", "TANK_TOP", "CAMISOLE", "OVERSHIRT",
            "OTHER_TOP", "UNKNOWN_TOP");
    private static final Set<String> BOTTOM_SUBCATEGORIES = Set.of(
            "JEANS", "STRAIGHT_PANTS", "SKIRT", "CASUAL_PANTS", "CARGO_PANTS", "TROUSERS",
            "SWEATPANTS", "LEGGINGS", "SHORTS", "DENIM_SHORTS", "OTHER_BOTTOM", "UNKNOWN_BOTTOM");
    private static final Set<String> OUTERWEAR_SUBCATEGORIES = Set.of(
            "JACKET", "DENIM_JACKET", "LEATHER_JACKET", "BLAZER", "TRENCH_COAT", "COAT", "DOWN_JACKET",
            "PUFFER_JACKET", "CARDIGAN", "WINDBREAKER", "OTHER_OUTERWEAR", "UNKNOWN_OUTERWEAR");
    private final FashionReferenceService references;
    private final FashionReferenceSemanticSearchService semantic;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private FashionRecommendationPreferences sharedColorPreferences;
    private List<FashionUserPreference> defaultPreferences(){
        String user=com.example.ykdsummer.ai.orchestration.AgentSessionContext.currentUserId();
        var scope=RecommendationPreferenceContext.current();if(scope!=null)user=scope.userId();
        return sharedColorPreferences==null||user==null||user.isBlank()?List.of():sharedColorPreferences.forUser(user);
    }
    private FashionDecisionEvidenceStore decisionEvidence;
    private com.example.ykdsummer.ai.service.AgentExpertCoordinator expertCoordinator;
    private StylingRecommendationService stylingRecommendations;
    @org.springframework.beans.factory.annotation.Value("${app.fashion.colors.maximum-approximate-delta-e:30}")
    private double maximumApproximateDeltaE=30;
    @org.springframework.beans.factory.annotation.Value("${app.fashion.colors.approximate-enabled:true}")
    private boolean approximateColorsEnabled=true;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setStylingRecommendations(StylingRecommendationService value){stylingRecommendations=value;}
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setExpertCoordinator(com.example.ykdsummer.ai.service.AgentExpertCoordinator value){expertCoordinator=value;}
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setDecisionEvidence(FashionDecisionEvidenceStore value){decisionEvidence=value;}

    public FashionDatasetCandidateService(FashionReferenceService references,
            ObjectProvider<FashionReferenceSemanticSearchService> semantic) {
        this.references = references;
        this.semantic = semantic.getIfAvailable();
    }

    public List<FashionExternalCandidate> search(FashionProductSearch request) {
        return searchWithDiagnostics(request).candidates();
    }

    public FashionDatasetSearchResult searchWithDiagnostics(FashionProductSearch request) {
        return searchWithDiagnostics(request, null);
    }

    /**
     * Searches the clean reference dataset with an explicit semantic query while
     * keeping structured filters controlled by the caller.  This is used by
     * anchor-driven companion retrieval: anchor attributes belong in the vector
     * query, but must not accidentally become hard filters on the companion
     * (for example, a blue vest must not force blue trousers).
     */
    public FashionDatasetSearchResult searchWithSemanticQuery(FashionProductSearch request,
            String semanticQueryOverride) {
        return searchWithDiagnostics(request, semanticQueryOverride, defaultPreferences());
    }

    /** Applies explicit persisted profile preferences only after hard category and attribute gates. */
    public FashionDatasetSearchResult searchWithSemanticQuery(FashionProductSearch request,
            String semanticQueryOverride, List<FashionUserPreference> preferences) {
        return searchWithDiagnostics(request, semanticQueryOverride, preferences);
    }

    private FashionDatasetSearchResult searchWithDiagnostics(FashionProductSearch request,
            String semanticQueryOverride) {
        return searchWithDiagnostics(request, semanticQueryOverride, defaultPreferences());
    }

    /** Retrieval only: the shared styling stage will rank the verified pool once. */
    public FashionDatasetSearchResult searchForStyling(FashionProductSearch request, String semanticQuery,
            List<FashionUserPreference> preferences) {
        return searchForStyling(request,semanticQuery,preferences,Set.of());
    }
    public FashionDatasetSearchResult searchForStyling(FashionProductSearch request, String semanticQuery,
            List<FashionUserPreference> preferences, Set<String> excludedCandidates) {
        return searchWithDiagnostics(request,semanticQuery,preferences,false,Set.copyOf(excludedCandidates));
    }
    /** Both semantic lanes share one authoritative hard-filter and ranking pass. */
    public FashionDatasetSearchResult searchForStyling(FashionProductSearch request, String originalQuery,
            String knowledgeQuery, List<FashionUserPreference> preferences, Set<String> excludedCandidates) {
        return searchWithDiagnostics(request,originalQuery,preferences,false,Set.copyOf(excludedCandidates),knowledgeQuery);
    }

    private FashionDatasetSearchResult searchWithDiagnostics(FashionProductSearch request,
            String semanticQueryOverride, List<FashionUserPreference> preferences) {
        return searchWithDiagnostics(request,semanticQueryOverride,preferences,true);
    }

    private FashionDatasetSearchResult searchWithDiagnostics(FashionProductSearch request,
            String semanticQueryOverride, List<FashionUserPreference> preferences, boolean evaluateExpert) {
        return searchWithDiagnostics(request,semanticQueryOverride,preferences,evaluateExpert,Set.of());
    }
    private FashionDatasetSearchResult searchWithDiagnostics(FashionProductSearch request,
            String semanticQueryOverride, List<FashionUserPreference> preferences, boolean evaluateExpert,
            Set<String> excludedCandidates) {
        return searchWithDiagnostics(request,semanticQueryOverride,preferences,evaluateExpert,excludedCandidates,"");
    }
    private FashionDatasetSearchResult searchWithDiagnostics(FashionProductSearch request,
            String semanticQueryOverride, List<FashionUserPreference> preferences, boolean evaluateExpert,
            Set<String> excludedCandidates, String knowledgeQuery) {
        if(request!=null){
            var branches=EffectiveColorContext.effective().searchBranches(request.categoryCode());
            if(branches.size()>1)return alternativeSearch(request,semanticQueryOverride,preferences,excludedCandidates,knowledgeQuery,branches);
        }
        long started=System.nanoTime();
        FashionProductSearch safe = PlannedColorPolicy.bindSearchColor(request == null
                ? new FashionProductSearch(null, null, null, null, null, null, null, null, 6) : request);
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("RETRIEVAL_INPUT",Map.of("proposed",request==null?Map.of():request,"effective",safe,"colorConditions",EffectiveColorContext.effective().constraints()));
        int limit = Math.max(1, Math.min(safe.limit() == null ? 6 : safe.limit(), 20));
        FashionResolvedSearch resolved = FashionQueryIntentResolver.resolve(safe,
                FashionSearchScope.EXTERNAL_CANDIDATE);
        WardrobeSearchCriteria criteria = resolved.criteria();
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("RETRIEVAL_CONDITIONS",Map.of("criteria",criteria.summary(),"conflicts",resolved.conflicts(),"colorPolicyHash",EffectiveColorContext.effective().hash(),"conditions",EffectiveColorContext.effective().constraints()));
        if (resolved.requiresClarification()) {
            String conflictQuery = semanticQueryOverride == null || semanticQueryOverride.isBlank()
                    ? query(safe, criteria) : safe(semanticQueryOverride);
            log.debug("fashion retrieval blocked pending clarification query='{}' criteria='{}' conflicts={}",
                    safe.keyword(), criteria.summary(), resolved.conflicts().size());
            var clarification=new FashionDatasetSearchResult(List.of(), conflictQuery, criteria.summary(),
                    0, 0, 0, 0, 0, 0, false, List.of(), semantic != null,
                    0, Set.of(), resolved.conflicts());
            if(decisionEvidence!=null)decisionEvidence.retrieval(clarification,preferences==null?List.of():preferences,(System.nanoTime()-started)/1_000_000);
            return clarification;
        }
        Set<String> approvedRelaxations = FashionSearchRelaxations.normalize(safe.allowedRelaxations()).stream()
                .filter(resolved::canRelax)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        WardrobeSearchCriteria relaxedCriteria = FashionQueryIntentResolver.relaxedCriteria(criteria,
                approvedRelaxations);
        boolean broadCategory = resolved.broadCategory();
        String query = semanticQueryOverride == null || semanticQueryOverride.isBlank()
                ? query(safe, criteria) : safe(semanticQueryOverride);
        int retrievalLimit = retrievalLimit(limit);
        boolean semanticQuery = semantic != null && !query.isBlank();
        List<SemanticReferenceGarmentMatch> semanticMatches = List.of();
        boolean semanticAvailable = false;
        if (semanticQuery) {
            // Production uses category pushdown and authoritative hard filtering.
            // Mockito/legacy callers that only implement searchGarments
            // still work through the compatibility fallback below.
            long vectorStarted=System.nanoTime();
            FashionReferenceSemanticSearchService.GarmentSearchResult evidence =
                    semantic.searchQualifiedGarments(query, criteria, retrievalLimit);
            semanticMatches = evidence == null
                    ? semantic.searchGarments(query, criteria, retrievalLimit)
                    : evidence.rawMatches();
            semanticAvailable = evidence == null || evidence.semanticAvailable();
            if (decisionEvidence != null && evidence != null) decisionEvidence.record("VECTOR_RETRIEVAL",
                    java.util.Map.of("lane", "ORIGINAL", "query", query, "criteria", criteria.summary(), "semanticAvailable", semanticAvailable,
                            "effectiveHits", semanticMatches.size(), "diagnostics", evidence.diagnostics()), (System.nanoTime()-vectorStarted)/1_000_000, semanticMatches.size());
            String extra=safe(knowledgeQuery);
            if(!extra.isBlank()&&!extra.equals(query)&&extra.length()<=1800) {
                try {
                    long supplementStarted=System.nanoTime();
                    var supplement=semantic.searchQualifiedGarments(extra,criteria,retrievalLimit);
                    List<SemanticReferenceGarmentMatch> additional=supplement==null
                            ?semantic.searchGarments(extra,criteria,retrievalLimit):supplement.rawMatches();
                    // Scores from different queries are not directly comparable. Slightly favor the original lane.
                    List<SemanticReferenceGarmentMatch> advisory=additional.stream()
                            .map(match->new SemanticReferenceGarmentMatch(match.look(),match.garment(),
                                    Math.max(0d,match.score())*.95d)).toList();
                    semanticMatches=mergePool(semanticMatches,advisory);
                    semanticAvailable|=supplement==null||supplement.semanticAvailable();
                    if(decisionEvidence!=null&&supplement!=null)decisionEvidence.record("VECTOR_RETRIEVAL",
                            java.util.Map.of("lane","KNOWLEDGE","query",extra,"criteria",criteria.summary(),
                                    "semanticAvailable",supplement.semanticAvailable(),"effectiveHits",additional.size(),
                                    "diagnostics",supplement.diagnostics()),(System.nanoTime()-supplementStarted)/1_000_000,additional.size());
                } catch(RuntimeException supplementalFailure) {
                    log.warn("Knowledge-assisted product retrieval unavailable; keeping original lane: {}",
                            supplementalFailure.toString());
                }
            }
        }
        // A semantic page is quality-gated by Qdrant's similarity threshold, but it may
        // contain fewer hard-compatible rows than the requested limit. Supplement only
        // that shortfall from the same authoritative structured pool. If every semantic
        // hit is rejected by a hard attribute but at least one hit is still in the
        // requested parent family, the vector page missed the structured candidate set;
        // use the deterministic pool to recover it. A page made entirely of sibling
        // categories remains fail-closed and is not supplemented by unrelated rows.
        FilteredMatches semanticFiltered = filterMatches(semanticMatches, resolved);
        boolean semanticHasCompatibleFamily = semanticQuery && !semanticMatches.isEmpty()
                && semanticMatches.stream().anyMatch(match -> match != null
                        && requestedParentFamilyMatches(criteria, match.garment()));
        // A full vector page can still be one repeated subtype/color. For a
        // broad request, fetch the authoritative structured pool so the final
        // ranking has actual alternatives to choose from.
        boolean needsDiversityPool = broadCategory && criteria.color().isBlank()
                && semanticFiltered.hardMatched().size() >= limit
                && (distinctSubcategories(semanticFiltered.hardMatched()) < Math.min(2, limit)
                    || distinctColors(semanticFiltered.hardMatched()) < Math.min(2, limit));
        // Explicit preferences must get a chance from the authoritative pool before
        // a high vector score or diversity replaces a fully matching option.
        boolean needsPreferencePool = (!criteria.fitCode().isBlank() || !criteria.styleTags().isEmpty()
                || !criteria.seasonTags().isEmpty() || !criteria.occasionTags().isEmpty())
                && semanticFiltered.hardMatched().stream().filter(m -> criteria.matches(m.garment())).count() < limit;
        // A companion request has a hard parent-category boundary. If the raw
        // vector page contains only sibling categories, the vector lane did not
        // produce a usable target page; recover from the authoritative MySQL
        // candidate pool instead of returning an empty result. The final
        // requestedCategoryMatches/resolved.matches gate still rejects every
        // wrong-category row, so this cannot turn a bottom into a top.
        boolean supplementStructuredPool = !semanticQuery || !semanticAvailable || semanticMatches.isEmpty()
                || !semanticHasCompatibleFamily
                || (semanticHasCompatibleFamily && semanticFiltered.hardMatched().size() < limit)
                || needsDiversityPool || needsPreferencePool || !excludedCandidates.isEmpty()
                || (preferences!=null&&!preferences.isEmpty()) || VisualRecommendationContext.active();
        var structuredScans=new ArrayList<com.example.ykdsummer.fashion.domain.FashionStructuredSearchScan>();
        List<SemanticReferenceGarmentMatch> structuredPool = supplementStructuredPool
                ? fallback(criteria,structuredScans) : List.of();
        List<SemanticReferenceGarmentMatch> matches = mergePool(semanticMatches, structuredPool);
        FilteredMatches filtered = filterMatches(matches, resolved);
        List<SemanticReferenceGarmentMatch> relaxedStructuredPool = List.of();
        if (!approvedRelaxations.isEmpty() && filtered.hardMatched().size() < limit) {
            relaxedStructuredPool = fallback(relaxedCriteria,structuredScans);
            matches = mergePool(matches, relaxedStructuredPool);
            filtered = filterMatches(matches, resolved);
        }
        int criteriaRejected = filtered.criteriaRejected();
        int categoryRejected = filtered.categoryRejected();
        List<SemanticReferenceGarmentMatch> hardMatched = filtered.hardMatched().stream()
            .filter(m->!excludedCandidates.contains("DATASET-"+m.look().referenceCode()+"-"+m.garment().itemIndex())).toList();
        List<SemanticReferenceGarmentMatch> relaxedMatches = relaxedMatches(matches, resolved, relaxedCriteria,
                approvedRelaxations).stream()
            .filter(m->!excludedCandidates.contains("DATASET-"+m.look().referenceCode()+"-"+m.garment().itemIndex())).toList();
        List<FashionUserPreference> safePreferences = preferences == null ? List.of() : preferences;
        long rankingStarted=System.nanoTime();
        RerankResult exactRanking = rerank(hardMatched, criteria, limit, broadCategory, safePreferences);
        List<SemanticReferenceGarmentMatch> selected = new ArrayList<>(exactRanking.matches());
        Map<GarmentKey, FashionCandidateScoreBreakdown> scoreBreakdowns =
                new LinkedHashMap<>(exactRanking.breakdowns());
        int selectedRelaxedCount = 0;
        if (selected.size() < limit) {
            Set<GarmentKey> selectedKeys = selected.stream()
                    .map(match -> new GarmentKey(match.look().id(), match.garment().itemIndex()))
                    .collect(java.util.stream.Collectors.toSet());
            RerankResult relaxedRanking = rerank(relaxedMatches, relaxedCriteria, limit, broadCategory,
                    safePreferences);
            for (SemanticReferenceGarmentMatch match : relaxedRanking.matches()) {
                if (selected.size() >= limit) break;
                GarmentKey key = new GarmentKey(match.look().id(), match.garment().itemIndex());
                if (selectedKeys.add(key)) {
                    selected.add(match);
                    scoreBreakdowns.put(key, relaxedRanking.breakdowns().get(key));
                    selectedRelaxedCount++;
                }
            }
        }
        log.info("Candidate metadata ranking completed, matched={}, durationMs={}",hardMatched.size(),(System.nanoTime()-rankingStarted)/1_000_000);
        String requestedColor=criteria.color().isBlank()?criteria.predicates().stream()
            .filter(p->p.attribute()==FashionQueryPredicate.Attribute.COLOR&&p.polarity()==FashionQueryPredicate.Polarity.INCLUDE)
            .map(FashionQueryPredicate::value).findFirst().orElse(""):criteria.color();
        List<FashionExternalCandidate> result = new ArrayList<>(selected.stream().map(this::candidate)
            .map(c->requestedColor.isBlank()?c:c.withColorMatch(colorMatch(requestedColor,c))).toList());
        if(approximateColorsEnabled&&!requestedColor.startsWith("EXACT:")&&!EffectiveColorContext.effective().requiresExact(requestedColor)
                &&result.size()<limit&&com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.recognized(requestedColor)) {
            result.addAll(approximateColors(criteria,requestedColor,safePreferences,excludedCandidates,result,limit-result.size(),structuredScans));
        }
        result=List.copyOf(result);
        List<FashionCandidateRetrievalEvidence> retrievalEvidence = retrievalEvidence(
                semanticMatches, structuredPool, relaxedStructuredPool, resolved, relaxedCriteria,
                approvedRelaxations, scoreBreakdowns, safePreferences);
        log.debug("fashion retrieval query='{}' category='{}' semantic={} semanticHits={} structuredFallback={} "
                        + "hardMatched={} relaxedMatched={} criteriaRejected={} categoryRejected={} returned={} topChannel={}",
                safe.keyword(), criteria.summary(), semanticQuery, semanticMatches.size(),
                structuredPool.size() + relaxedStructuredPool.size(), hardMatched.size(), relaxedMatches.size(),
                criteriaRejected, categoryRejected, result.size(),
                result.isEmpty() ? "NONE" : result.getFirst().retrievalChannel());
        var decision=new FashionDatasetSearchResult(result, query, criteria.summary(), semanticMatches.size(),
                semanticFiltered.hardMatched().size(), structuredPool.size() + relaxedStructuredPool.size(), hardMatched.size(), criteriaRejected,
                categoryRejected,
                !structuredPool.isEmpty() || !relaxedStructuredPool.isEmpty(), retrievalEvidence, semanticAvailable,
                selectedRelaxedCount, approvedRelaxations, List.of(),structuredScans);
        if(decisionEvidence!=null) decisionEvidence.retrieval(decision,safePreferences,(System.nanoTime()-started)/1_000_000);
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("RETRIEVAL_FUNNEL",Map.ofEntries(
            Map.entry("semanticHits",semanticMatches.size()),Map.entry("structuredPoolHits",structuredPool.size()+relaxedStructuredPool.size()),
            Map.entry("hardMatched",hardMatched.size()),Map.entry("criteriaRejected",criteriaRejected),Map.entry("categoryRejected",categoryRejected),
            Map.entry("returned",result.size()),Map.entry("colorTiers",result.stream().collect(java.util.stream.Collectors.groupingBy(c->c.colorMatch().mode(),java.util.stream.Collectors.counting()))),
            Map.entry("structuredScans",structuredScans),Map.entry("scanLimited",decision.structuredBudgetLimited()),Map.entry("selected",result.stream().map(FashionExternalCandidate::candidateCode).toList()),
            Map.entry("elapsedMs",(System.nanoTime()-started)/1_000_000)));
        var expertIntent=com.example.ykdsummer.ai.orchestration.AgentExpertContext.current();
        String owner=com.example.ykdsummer.ai.orchestration.AgentSessionContext.currentUserId();
        if(evaluateExpert&&expertCoordinator!=null&&expertIntent!=null&&owner!=null&&!owner.isBlank()&&AgentExpertEvidence.verifiable(result)) {
            var correlation=RecommendationPreferenceContext.current();
            String requestId=correlation==null?com.example.ykdsummer.ai.orchestration.AgentTurnContextHolder.current()
                .map(t->t.traceId()).orElse("gateway-query"):correlation.requestId();
            List<FashionExternalCandidate> ranked;
            if(stylingRecommendations!=null) {
                var constraints=expertIntent.constraints();
                if(constraints instanceof com.fasterxml.jackson.databind.node.ObjectNode object)
                    object.set("query",new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(Map.of("description",query,"category",safe(safe.categoryCode()),"criteria",criteria.summary())));
                ranked=stylingRecommendations.rank(owner,requestId,"EXTERNAL_CANDIDATE",expertIntent.targetSlot(),"",constraints,
                    null,result,result,Set.of(),expertIntent.capabilities(),Math.min(6,Math.max(1,safe.limit())));
                var orderedIds=ranked.stream().map(FashionExternalCandidate::candidateCode).collect(java.util.stream.Collectors.toSet());
                ranked=java.util.stream.Stream.concat(ranked.stream(),result.stream().filter(c->!orderedIds.contains(c.candidateCode()))).toList();
            }else {
                var expertRequest=expertCoordinator.request(owner,requestId,"GATEWAY",expertIntent,
                    result.stream().map(AgentExpertEvidence::fact).toList(),null,Set.of(),Math.min(6,Math.max(1,safe.limit())));
                ranked=AgentExpertEvidence.reorder(result,expertCoordinator.evaluate(expertRequest).candidateIds());
            }
            ranked=ranked.stream().sorted(com.example.ykdsummer.fashion.domain.FashionColorMatch.ordering()).toList();
            decision=new FashionDatasetSearchResult(ranked,decision.query(),decision.criteriaSummary(),decision.semanticHits(),
                decision.semanticHardMatched(),decision.structuredPoolHits(),decision.hardMatched(),decision.criteriaRejected(),
                decision.categoryRejected(),decision.usedStructuredPool(),decision.retrievalEvidence(),decision.semanticAvailable(),
                decision.relaxedMatched(),decision.appliedRelaxations(),decision.conflicts(),decision.structuredScans());
        }
        return decision;
    }

    private static FilteredMatches filterMatches(List<SemanticReferenceGarmentMatch> matches,
            FashionResolvedSearch resolved) {
        int criteriaRejected = 0;
        int categoryRejected = 0;
        List<SemanticReferenceGarmentMatch> hardMatched = new ArrayList<>();
        WardrobeSearchCriteria criteria = resolved.criteria();
        for (SemanticReferenceGarmentMatch match : matches) {
            if (match == null || match.garment() == null) {
                criteriaRejected++;
                continue;
            }
            if (!requestedCategoryMatches(criteria, match.garment())) {
                categoryRejected++;
                continue;
            }
            if (!resolved.matches(match.garment())) {
                criteriaRejected++;
                continue;
            }
            hardMatched.add(match);
        }
        return new FilteredMatches(List.copyOf(hardMatched), criteriaRejected, categoryRejected);
    }

    private List<FashionCandidateRetrievalEvidence> retrievalEvidence(
            List<SemanticReferenceGarmentMatch> semanticMatches,
            List<SemanticReferenceGarmentMatch> structuredPool,
            List<SemanticReferenceGarmentMatch> relaxedStructuredPool,
            FashionResolvedSearch resolved,
            WardrobeSearchCriteria relaxedCriteria,
            Set<String> approvedRelaxations,
            Map<GarmentKey, FashionCandidateScoreBreakdown> scoreBreakdowns,
            List<FashionUserPreference> preferences) {
        Map<GarmentKey, FashionCandidateRetrievalEvidence> evidence = new LinkedHashMap<>();
        addEvidence(evidence, semanticMatches, resolved, relaxedCriteria, approvedRelaxations,
                scoreBreakdowns, preferences, "SEMANTIC_VECTOR");
        addEvidence(evidence, structuredPool, resolved, relaxedCriteria, approvedRelaxations,
                scoreBreakdowns, preferences, "STRUCTURED_ATTRIBUTE");
        addEvidence(evidence, relaxedStructuredPool, resolved, relaxedCriteria, approvedRelaxations,
                scoreBreakdowns, preferences, "STRUCTURED_RELAXED");
        return List.copyOf(evidence.values());
    }

    private void addEvidence(
            Map<GarmentKey, FashionCandidateRetrievalEvidence> evidence,
            List<SemanticReferenceGarmentMatch> matches,
            FashionResolvedSearch resolved,
            WardrobeSearchCriteria relaxedCriteria,
            Set<String> approvedRelaxations,
            Map<GarmentKey, FashionCandidateScoreBreakdown> scoreBreakdowns,
            List<FashionUserPreference> preferences,
            String channel) {
        if (matches == null) return;
        int rank = 0;
        WardrobeSearchCriteria criteria = resolved.criteria();
        for (SemanticReferenceGarmentMatch match : matches) {
            rank++;
            if (match == null || match.look() == null || match.garment() == null) continue;
            FashionReferenceGarment garment = match.garment();
            boolean categoryMatched = requestedCategoryMatches(criteria, garment);
            boolean hardMatched = categoryMatched && resolved.matches(garment);
            boolean relaxedMatch = !hardMatched && categoryMatched && relaxedCriteria != null
                    && relaxedCriteria.matchesHard(garment);
            String matchMode = hardMatched ? "EXACT" : relaxedMatch
                    ? relaxationMode(approvedRelaxations) : "FILTERED";
            String reason = relaxedMatch ? matchMode
                    : filterReason(criteria, garment, resolved, categoryMatched, hardMatched);
            GarmentKey key = new GarmentKey(match.look().id(), garment.itemIndex());
            FashionCandidateScoreBreakdown breakdown = scoreBreakdowns.getOrDefault(key,
                    scoreBreakdown(match, criteria, 0d, List.of(), preferences));
            evidence.putIfAbsent(key,
                    new FashionCandidateRetrievalEvidence(
                            candidate(match).candidateCode(), resolved.sourceScope().code(), channel,
                            rank, match.score(), garment.categoryCode(), garment.subCategoryCode(),
                            garment.colorPrimary(), garment.fitCode(), garment.silhouetteCode(),
                            garment.lengthCode(), garment.patternCode(), garment.sleeveCode(), garment.collarCode(),
                            garment.closureCode(), garment.legShapeCode(), garment.materialTags(),
                            categoryMatched, hardMatched, matchMode, reason, breakdown));
        }
    }

    private static List<SemanticReferenceGarmentMatch> relaxedMatches(
            List<SemanticReferenceGarmentMatch> matches,
            FashionResolvedSearch resolved,
            WardrobeSearchCriteria relaxedCriteria,
            Set<String> approvedRelaxations) {
        if (matches == null || matches.isEmpty() || approvedRelaxations.isEmpty()) return List.of();
        List<SemanticReferenceGarmentMatch> result = new ArrayList<>();
        for (SemanticReferenceGarmentMatch match : matches) {
            if (match == null || match.garment() == null) continue;
            FashionReferenceGarment garment = match.garment();
            if (requestedCategoryMatches(resolved.criteria(), garment)
                    && !resolved.matches(garment) && relaxedCriteria.matches(garment)) {
                result.add(match);
            }
        }
        return List.copyOf(result);
    }

    private static String relaxationMode(Set<String> approvedRelaxations) {
        List<String> dimensions = new ArrayList<>();
        if (approvedRelaxations.contains(FashionSearchRelaxations.COLOR_TONE)) dimensions.add("COLOR");
        if (approvedRelaxations.contains(FashionSearchRelaxations.FIT)) dimensions.add("FIT");
        return dimensions.isEmpty() ? "FILTERED" : "RELAXED_" + String.join("+", dimensions);
    }

    private static String filterReason(
            WardrobeSearchCriteria criteria,
            FashionReferenceGarment garment,
            FashionResolvedSearch resolved,
            boolean categoryMatched,
            boolean hardMatched) {
        if (hardMatched) return "ACCEPTED";
        if (!categoryMatched) {
            return sameParentFamily(criteria, garment) ? "SUBCATEGORY_MISMATCH" : "CATEGORY_MISMATCH";
        }
        String predicateReason = criteria.hardMismatchReason(garment);
        if (!predicateReason.isBlank()) return predicateReason;
        if (containsToken(criteria.excludedCategoryCodes(), garment.categoryCode())
                || containsToken(criteria.excludedCategoryCodes(), garment.subCategoryCode())) {
            return "EXCLUDED_SUBCATEGORY";
        }
        if (!criteria.color().isBlank()
                && !FashionAttributeNormalizer.colorVariants(criteria.color())
                .contains(token(garment.colorPrimary()))) {
            return "PRIMARY_COLOR_MISMATCH";
        }
                if (containsAnyColor(criteria.excludedColors(), garment)) return "EXCLUDED_COLOR";
        if (!criteria.material().isBlank() && !materialMatches(garment.materialTags(), criteria.material())) {
            return "MATERIAL_MISMATCH";
        }
        if (containsAnyMaterial(garment.materialTags(), criteria.excludedMaterials())) {
            return "EXCLUDED_MATERIAL";
        }
        if (!criteria.lengthCode().isBlank() && !criteria.lengthCode().equals(token(garment.lengthCode()))) {
            return "LENGTH_MISMATCH";
        }
        if (!criteria.patternCode().isBlank() && !patternMatches(criteria.patternCode(), garment.patternCode())) {
            return "PATTERN_MISMATCH";
        }
        if (!resolved.matches(garment)) return "ATTRIBUTE_MISMATCH";
        return "HARD_CONSTRAINT_MISMATCH";
    }

    private static boolean sameParentFamily(WardrobeSearchCriteria criteria, FashionReferenceGarment garment) {
        if (criteria == null || garment == null) return false;
        String parent = token(garment.categoryCode());
        if ("TOP".equals(parent)) {
            return criteria.categoryCodes().stream().anyMatch(TOP_SUBCATEGORIES::contains)
                    || criteria.categoryCodes().contains("TOP");
        }
        if ("BOTTOM".equals(parent)) {
            return criteria.categoryCodes().stream().anyMatch(BOTTOM_SUBCATEGORIES::contains)
                    || criteria.categoryCodes().contains("BOTTOM");
        }
        if ("OUTERWEAR".equals(parent)) {
            return criteria.categoryCodes().stream().anyMatch(OUTERWEAR_SUBCATEGORIES::contains)
                    || criteria.categoryCodes().contains("OUTERWEAR");
        }
        return false;
    }

    private static boolean containsToken(Set<String> expected, String actual) {
        return expected != null && expected.contains(token(actual));
    }

    private static boolean containsAnyColor(Set<String> excluded, FashionReferenceGarment garment) {
        if (excluded == null || excluded.isEmpty()) return false;
        Set<String> variants = excluded.stream()
                .flatMap(value -> FashionAttributeNormalizer.colorVariants(value).stream())
                .collect(java.util.stream.Collectors.toSet());
        return variants.contains(token(garment.colorPrimary()))
                || (garment.secondaryColors() != null && garment.secondaryColors().stream()
                        .map(FashionDatasetCandidateService::token).anyMatch(variants::contains));
    }

    /** A separate bounded pool: only positive color is replaced, all other constraints remain. */
    private List<FashionExternalCandidate> approximateColors(WardrobeSearchCriteria criteria,String target,
            List<FashionUserPreference> preferences,Set<String> excluded,List<FashionExternalCandidate> exact,int wanted,
            List<com.example.ykdsummer.fashion.domain.FashionStructuredSearchScan> scans) {
        // A multi-color AND requirement is not a single swatch search: never discard its other required colors.
        if(criteria.predicates().stream().filter(p->p.attribute()==FashionQueryPredicate.Attribute.COLOR
                &&p.polarity()==FashionQueryPredicate.Polarity.INCLUDE).map(FashionQueryPredicate::value).distinct().count()>1)return List.of();
        if(EffectiveColorContext.effective().constraints().stream()
                .filter(c->c.operation()==com.example.ykdsummer.fashion.domain.ColorConstraint.Operation.INCLUDE&&c.strength()==com.example.ykdsummer.fashion.domain.ColorConstraint.Strength.HARD
                        &&c.anyOfGroup().isBlank()&&c.matchScope()!=com.example.ykdsummer.fashion.domain.ColorConstraint.MatchScope.TONE
                        &&(criteria.categoryCodes().isEmpty()||EffectiveColorPolicy.overlaps(c.category(),criteria.categoryCodes().iterator().next())))
                .map(com.example.ykdsummer.fashion.domain.ColorConstraint::value).distinct().count()>1)return List.of();
        var budget=com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder.current().orElse(null);
        if(budget!=null&&budget.remainingTimeMillis()<=0){scans.add(new com.example.ykdsummer.fashion.domain.FashionStructuredSearchScan("TIME_LIMIT",0,0,0));return List.of();}
        var remaining=criteria.withoutPositiveColor();
        var page=references.searchHardWithEvidence(remaining,2000);
        List<FashionReferenceLook> looks=page==null?references.searchHard(remaining,2000):page.looks();
        if(page!=null)scans.add(new com.example.ykdsummer.fashion.domain.FashionStructuredSearchScan(page.completion().name(),page.scanned(),page.pages(),page.elapsedMs()));
        var seen=new HashSet<>(exact.stream().map(FashionExternalCandidate::candidateCode).toList());
        var images=new HashSet<>(exact.stream().map(FashionExternalCandidate::imageSha256).filter(s->!s.isBlank()).toList());
        var near=new ArrayList<FashionExternalCandidate>();
        var rejectedReasons=new java.util.LinkedHashMap<String,Integer>();
        search:for(var look:looks)for(var g:look.garments()) {
            if(budget!=null&&budget.remainingTimeMillis()<=0){scans.add(new com.example.ykdsummer.fashion.domain.FashionStructuredSearchScan("TIME_LIMIT",0,0,0));break search;}
            String id="DATASET-"+look.referenceCode()+"-"+g.itemIndex();
            String rejectedReason=seen.contains(id)||excluded.contains(id)?"ALREADY_SELECTED_OR_EXCLUDED":
                !requestedCategoryMatches(remaining,g)||!remaining.matchesHard(g)?"NON_COLOR_CONDITION":
                !VisualRecommendationContext.acceptsApproximate(g)?"VISUAL_QUERY_CONDITION":
                !EffectiveColorContext.accepts(g)?(com.example.ykdsummer.fashion.domain.FashionPreferredColorMatching.usable(g.colorPrimary(),g.attributesJson())?"COLOR_POLICY":"UNKNOWN_OR_UNCERTAIN_COLOR"):
                !colorPreferenceEvidenceAccepts(g,preferences)||preferences.stream().anyMatch(p->"NEGATIVE".equals(p.polarity())&&!FashionRecommendationPreferences.isSoftNegative(p)
                    &&!VisualRecommendationContext.overridden(p)&&com.example.ykdsummer.fashion.domain.FashionVisualFeatures.matches(g,p))?"PREFERENCE_OR_EVIDENCE":"";
            if(!rejectedReason.isBlank()){rejectedReasons.merge(rejectedReason,1,Integer::sum);continue;}
            var match=EffectiveColorContext.effective().preferredMatch(target,g,maximumApproximateDeltaE)
                .or(()->com.example.ykdsummer.fashion.domain.FashionPreferredColorMatching.match(target,g.colorPrimary(),g.secondaryColors(),g.attributesJson(),maximumApproximateDeltaE,true));
            if(match.isEmpty()){rejectedReasons.merge("NO_COLOR_MATCH",1,Integer::sum);continue;}
            if(g.cutoutAssetId()==null||g.cutoutAssetId().isBlank()||g.cutoutAssetVersion()<1){rejectedReasons.merge("MISSING_ASSET",1,Integer::sum);continue;}
            var c=candidate(new SemanticReferenceGarmentMatch(look,g,-1d)).withColorMatch(match.get());
            if(!c.imageSha256().isBlank()&&images.contains(c.imageSha256()))continue;
            near.add(c);seen.add(id);
        }
        near.sort(com.example.ykdsummer.fashion.domain.FashionColorMatch.ordering().thenComparing(FashionExternalCandidate::candidateCode));
        var chosen=new ArrayList<FashionExternalCandidate>();
        int imageChecks=0,maximumImageChecks=Math.min(200,Math.max(20,wanted*5));
        for(var c:near){
            if(budget!=null&&budget.remainingTimeMillis()<=0){scans.add(new com.example.ykdsummer.fashion.domain.FashionStructuredSearchScan("TIME_LIMIT",imageChecks,1,0));break;}
            if(imageChecks>=maximumImageChecks)break;
            if(!c.imageSha256().isBlank()&&images.contains(c.imageSha256()))continue;
            imageChecks++;if(image(c).filter(bytes->bytes.length>0).isEmpty()){rejectedReasons.merge("IMAGE_UNAVAILABLE",1,Integer::sum);continue;}
            if(!c.imageSha256().isBlank())images.add(c.imageSha256());
            chosen.add(c);if(chosen.size()==wanted)break;
        }
        if(chosen.size()<wanted&&imageChecks>=maximumImageChecks)
            scans.add(new com.example.ykdsummer.fashion.domain.FashionStructuredSearchScan("IMAGE_CHECK_LIMIT",imageChecks,1,0));
        if(decisionEvidence!=null)decisionEvidence.record("COLOR_APPROXIMATE_RETRIEVAL",Map.of("target",target,
            "policyVersion",com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.version(),"eligible",near.size(),"selected",chosen,
            "maximumDeltaE",maximumApproximateDeltaE,"imageChecks",imageChecks,
            "matchingPolicy",EffectiveColorContext.effective().constraints().stream().filter(c->c.value().equals(com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.code(target))).toList(),
            "rejectedReasons",rejectedReasons,
            "tiers",chosen.stream().collect(java.util.stream.Collectors.groupingBy(c->c.colorMatch().mode(),java.util.stream.Collectors.counting()))),0,chosen.size());
        return List.copyOf(chosen);
    }

    private com.example.ykdsummer.fashion.domain.FashionColorMatch colorMatch(String target,FashionExternalCandidate c){
        var g=references.activeById(c.sourceLookId()).stream().flatMap(l->l.garments().stream()).filter(v->v.itemIndex()==c.sourceItemIndex()).findFirst();
        if(g.isPresent()&&!EffectiveColorContext.effective().requiresExact(target)&&!target.startsWith("EXACT:"))
            return EffectiveColorContext.effective().preferredMatch(target,g.get(),maximumApproximateDeltaE)
                .or(()->com.example.ykdsummer.fashion.domain.FashionPreferredColorMatching.match(target,g.get().colorPrimary(),g.get().secondaryColors(),g.get().attributesJson(),maximumApproximateDeltaE,false))
                .orElse(com.example.ykdsummer.fashion.domain.FashionColorMatch.exact(target,c.colorPrimary()));
        return com.example.ykdsummer.fashion.domain.FashionColorMatch.exact(target,c.colorPrimary());
    }

    private static boolean containsAnyMaterial(List<String> actual, Set<String> excluded) {
        return excluded != null && excluded.stream().anyMatch(expected -> materialMatches(actual, expected));
    }

    private static boolean materialMatches(List<String> actual, String expected) {
        if (actual == null || expected == null) return false;
        String normalized = token(expected);
        return actual.stream().map(FashionDatasetCandidateService::token).anyMatch(value ->
                switch (normalized) {
                    case "DENIM" -> value.equals("DENIM") || value.contains("DENIM") || value.contains("JEAN");
                    case "COTTON" -> value.equals("COTTON") || value.startsWith("COTTON_");
                    case "KNIT" -> Set.of("KNIT", "KNIT_UNSPECIFIED", "KNITTED", "KNITWEAR").contains(value);
                    default -> value.equals(normalized);
                });
    }

    private static boolean patternMatches(String expected, String actual) {
        Set<String> variants = switch (token(expected)) {
            case "CHECKED" -> Set.of("CHECKED", "PLAID");
            case "PRINT" -> Set.of("PRINT", "PRINTED", "GRAPHIC");
            default -> Set.of(token(expected));
        };
        return variants.contains(token(actual));
    }

    public boolean hasDeliverableImage(FashionReferenceGarment garment) {
        if(garment.cutoutAssetId()==null || garment.cutoutAssetId().isBlank() || garment.cutoutAssetVersion()<1)return false;
        return references.garmentImage(garment.cutoutAssetId(),garment.cutoutAssetVersion())
            .filter(bytes->bytes.length>0).isPresent();
    }

    /** Final catalog re-read, before any bytes or previews can leave the backend. */
    public boolean colorEligible(FashionExternalCandidate candidate) {
        EffectiveColorContext.verifyCurrent();
        var prefs=defaultPreferences();
        if(EffectiveColorContext.effective().constraints().isEmpty()&&prefs.isEmpty()&&!VisualRecommendationContext.active())return true;
        return references.activeById(candidate.sourceLookId()).stream().flatMap(l->l.garments().stream())
            .filter(g->g.itemIndex()==candidate.sourceItemIndex()&&g.cutoutAssetVersion()==candidate.imageAssetVersion()
                &&java.util.Objects.equals(g.cutoutAssetId(),candidate.imageAssetId()))
            .anyMatch(g->{
                String reason="";
                if(!EffectiveColorContext.accepts(g))reason="DELIVERY_COLOR_POLICY";
                else if(!(candidate.colorMatch()!=null&&!Set.of("EXACT","UNSPECIFIED").contains(candidate.colorMatch().mode())?
                    VisualRecommendationContext.acceptsApproximate(g):VisualRecommendationContext.accepts(g)))reason="DELIVERY_SEARCH_SHEET";
                else if(!FashionRecommendationPolicy.colorEvidenceAccepts(g,false,prefs,java.util.Set.of()))reason="DELIVERY_COLOR_EVIDENCE";
                else if(prefs.stream().anyMatch(p->"NEGATIVE".equals(p.polarity())&&!FashionRecommendationPreferences.isSoftNegative(p)
                    &&com.example.ykdsummer.fashion.domain.FashionVisualFeatures.matches(g,p)))reason="DELIVERY_PREFERENCE_EXCLUSION";
                if(!reason.isBlank())SearchFilterDiagnostics.rejected(reason,g);
                return reason.isBlank();
            });
    }
    public Optional<byte[]> image(FashionExternalCandidate candidate) {
        if (candidate == null || !colorEligible(candidate) || candidate.imageAssetId().isBlank() || candidate.imageAssetVersion() < 1) {
            return Optional.empty();
        }
        return references.garmentImage(candidate.imageAssetId(), candidate.imageAssetVersion());
    }

    /**
     * Resolves an already-sent clean-dataset image without re-running visual recognition.
     * The imported manifest carries the source cutout SHA, so this lookup is deterministic
     * and does not turn an external candidate into a user's wardrobe item.
     */
    public List<FashionExternalCandidate> findByImageSha256(String sha256) {
        String expected = normalizeSha256(sha256);
        if (expected.isBlank()) return List.of();
        List<FashionExternalCandidate> result = new ArrayList<>();
        for (FashionReferenceLook look : references.activeByGarmentSha256(expected)) {
            for (FashionReferenceGarment garment : look.garments()) {
                if (expected.equals(normalizeSha256(garment.cutoutSha256()))) {
                    result.add(candidate(new SemanticReferenceGarmentMatch(look, garment, 1d)));
                }
            }
        }
        return List.copyOf(result);
    }

    /** Resolves an external candidate code from the active clean dataset. */
    public Optional<FashionExternalCandidate> findByCandidateCode(String candidateCode) {
        String expected = safe(candidateCode);
        if (expected.isBlank()) return Optional.empty();
        if (!expected.regionMatches(true,0,"DATASET-",0,8)) return Optional.empty();
        int separator=expected.lastIndexOf('-');
        if(separator<=8)return Optional.empty();
        try {
            String code=expected.substring(8,separator);
            int item=Integer.parseInt(expected.substring(separator+1));
            return references.activeByReferenceCode(code).flatMap(look->look.garments().stream()
                .filter(g->g.itemIndex()==item)
                .map(g->candidate(new SemanticReferenceGarmentMatch(look,g,1d)))
                .filter(c->expected.equalsIgnoreCase(c.candidateCode())).findFirst());
        } catch(NumberFormatException invalid) { return Optional.empty(); }
    }

    /** Returns all active candidates belonging to one public Look. */
    public List<FashionExternalCandidate> findBySourceLookId(long lookId) {
        if (lookId <= 0) return List.of();
        return references.activeById(lookId).map(look->look.garments().stream()
            .map(g->candidate(new SemanticReferenceGarmentMatch(look,g,-1d))).toList()).orElse(List.of());
    }

    /** Same-look supplements must pass the current request's visual/weather gate too. */
    public List<FashionExternalCandidate> findPolicyAllowedBySourceLookId(long lookId) {
        if(!VisualRecommendationContext.active())return findBySourceLookId(lookId);
        return references.activeById(lookId).map(look->look.garments().stream()
            .filter(VisualRecommendationContext::accepts)
            .map(g->candidate(new SemanticReferenceGarmentMatch(look,g,-1d))).toList()).orElse(List.of());
    }

    private List<SemanticReferenceGarmentMatch> fallback(WardrobeSearchCriteria criteria,List<com.example.ykdsummer.fashion.domain.FashionStructuredSearchScan> scans) {
        List<SemanticReferenceGarmentMatch> matches = new ArrayList<>();
        var page=references.searchHardWithEvidence(criteria,2000);
        var looks=page==null?references.searchHard(criteria,2000):page.looks();
        if(page!=null)scans.add(new com.example.ykdsummer.fashion.domain.FashionStructuredSearchScan(page.completion().name(),page.scanned(),page.pages(),page.elapsedMs()));
        for (FashionReferenceLook look : looks) {
            for (FashionReferenceGarment garment : look.garments()) {
                if (criteria.matchesHard(garment)) {
                    matches.add(new SemanticReferenceGarmentMatch(look, garment, -1d));
                    // The SQL page is already bounded. Apply exclusions and current policy
                    // before the final ranking limit, so rejected rows do not consume slots.
                }
            }
        }
        return List.copyOf(matches);
    }

    private static boolean colorPreferenceEvidenceAccepts(FashionReferenceGarment g,List<FashionUserPreference> preferences) {
        var state=VisualRecommendationContext.snapshot();
        return FashionRecommendationPolicy.colorEvidenceAccepts(g,false,preferences,state==null?Set.of():state.overridden());
    }

    private static RerankResult rerank(
            List<SemanticReferenceGarmentMatch> matches, WardrobeSearchCriteria criteria, int limit,
            boolean broadCategory, List<FashionUserPreference> preferences) {
        List<SemanticReferenceGarmentMatch> remaining = new ArrayList<>();
        Map<String,Integer> rejected=new LinkedHashMap<>();
        for(var match:matches) {
            var garment=match.garment();
            String reason=!colorPreferenceEvidenceAccepts(garment,preferences)?"COLOR_EVIDENCE":
                    preferences.stream().anyMatch(p->"NEGATIVE".equals(p.polarity())
                        &&!FashionRecommendationPreferences.isSoftNegative(p)&&!VisualRecommendationContext.overridden(p)
                        &&com.example.ykdsummer.fashion.domain.FashionVisualFeatures.matches(garment,p))?"PREFERENCE_EXCLUSION":
                    !VisualRecommendationContext.accepts(garment)?"CURRENT_QUERY_OR_CONTEXT":"";
            if(reason.isBlank())remaining.add(match);else rejected.merge(reason,1,Integer::sum);
        }
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("PREFERENCE_FILTER",Map.of(
                "negativeColorCoverage","PRIMARY","inputCount",matches.size(),"acceptedCount",remaining.size(),"rejections",rejected));
        List<SemanticReferenceGarmentMatch> selected = new ArrayList<>();
        Map<GarmentKey, FashionCandidateScoreBreakdown> breakdowns = new LinkedHashMap<>();
        Set<Long> lookIds = new HashSet<>();
        Set<String> imageHashes = new HashSet<>();
        Set<String> subCategories = new HashSet<>();
        Map<String, Integer> colors = new HashMap<>();
        boolean diversify = broadCategory && criteria.color().isBlank()
                && distinctSubcategories(matches) > 1;
        boolean diversifyColor = broadCategory && criteria.color().isBlank()
                && distinctColors(matches) > 1;
        while (!remaining.isEmpty() && selected.size() < limit) {
            boolean completePreferenceAvailable = remaining.stream().anyMatch(m -> criteria.matches(m.garment()));
            List<SemanticReferenceGarmentMatch> eligible = completePreferenceAvailable
                    ? remaining.stream().filter(m -> criteria.matches(m.garment())).toList() : remaining;
            boolean hasNewSubtype = diversify && subCategories.size() < Math.min(2, limit)
                    && eligible.stream().anyMatch(match -> !subCategories.contains(
                            token(match.garment().subCategoryCode())));
            boolean hasUnderrepresentedSubtype = diversify && selected.size() >= 2
                    && eligible.stream().anyMatch(match -> !subCategories.contains(
                            token(match.garment().subCategoryCode())));
            boolean hasOtherColor = diversifyColor && eligible.stream().anyMatch(match ->
                    colors.getOrDefault(diversityColorFamily(match.garment().colorPrimary()), 0) < 2);
            int bestIndex = -1;
            SemanticReferenceGarmentMatch bestMatch = null;
            FashionCandidateScoreBreakdown bestBreakdown = null;
            // Prefer both subtype and color variety. If the two constraints conflict,
            // keep color variety first; otherwise a broad search can return fewer
            // than requested even though suitable candidates remain in the pool.
            for (int phase = 0; phase < 3 && bestIndex < 0; phase++) {
                for (int index = 0; index < remaining.size(); index++) {
                    SemanticReferenceGarmentMatch match = remaining.get(index);
                    if (completePreferenceAvailable && !criteria.matches(match.garment())) continue;
                    String subtype = token(match.garment().subCategoryCode());
                    if (phase == 0 && (hasNewSubtype || hasUnderrepresentedSubtype)
                            && subCategories.contains(subtype)
                            && selected.stream().filter(value -> subtype.equals(
                                    token(value.garment().subCategoryCode()))).count() >= 2) {
                        continue;
                    }
                    if (phase < 2 && hasOtherColor
                            && colors.getOrDefault(diversityColorFamily(match.garment().colorPrimary()), 0) >= 2) {
                        continue;
                    }
                    DuplicatePenalty penalty = duplicatePenalty(match, broadCategory, lookIds, imageHashes,
                            subCategories, colors);
                    FashionCandidateScoreBreakdown breakdown = scoreBreakdown(
                            match, criteria, penalty.value(), penalty.signals(), preferences);
                    if (better(match, breakdown, bestMatch, bestBreakdown)) {
                        bestIndex = index;
                        bestMatch = match;
                        bestBreakdown = breakdown;
                    }
                }
            }
            if (bestIndex < 0 || bestMatch == null) break;
            remaining.remove(bestIndex);
            selected.add(bestMatch);
            GarmentKey key = new GarmentKey(bestMatch.look().id(), bestMatch.garment().itemIndex());
            breakdowns.put(key, bestBreakdown);
            lookIds.add(bestMatch.look().id());
            String imageHash = normalizeSha256(bestMatch.garment().cutoutSha256());
            if (!imageHash.isBlank()) imageHashes.add(imageHash);
            subCategories.add(token(bestMatch.garment().subCategoryCode()));
            colors.merge(diversityColorFamily(bestMatch.garment().colorPrimary()), 1, Integer::sum);
        }
        return new RerankResult(List.copyOf(selected), Map.copyOf(breakdowns));
    }

    private static long distinctSubcategories(List<SemanticReferenceGarmentMatch> matches) {
        return matches.stream().filter(match -> match != null && match.garment() != null)
                .map(match -> token(match.garment().subCategoryCode())).distinct().count();
    }

    private static long distinctColors(List<SemanticReferenceGarmentMatch> matches) {
        return matches.stream().filter(match -> match != null && match.garment() != null)
                .map(match -> diversityColorFamily(match.garment().colorPrimary())).distinct().count();
    }

    /** Shades belong to one visual family when measuring candidate variety. */
    private static String diversityColorFamily(String color) {
        String value = token(color);
        return switch (value) {
            case "LIGHT_GRAY", "DARK_GRAY", "CHARCOAL" -> "GRAY";
            case "OFF_WHITE", "IVORY", "CREAM" -> "WHITE";
            case "NAVY", "DARK_BLUE", "LIGHT_BLUE", "SKY_BLUE", "DENIM_BLUE", "BLUE_GRAY" -> "BLUE";
            case "DARK_BROWN" -> "BROWN";
            case "LIGHT_KHAKI" -> "KHAKI";
            default -> value;
        };
    }

    private static DuplicatePenalty duplicatePenalty(
            SemanticReferenceGarmentMatch match,
            boolean broadCategory,
            Set<Long> lookIds,
            Set<String> imageHashes,
            Set<String> subCategories,
            Map<String, Integer> colors) {
        double value = 0d;
        List<String> signals = new ArrayList<>();
        if (lookIds.contains(match.look().id())) {
            value -= 0.12d;
            signals.add("DUPLICATE_LOOK_PENALTY");
        }
        String imageHash = normalizeSha256(match.garment().cutoutSha256());
        if (!imageHash.isBlank() && imageHashes.contains(imageHash)) {
            value -= 0.35d;
            signals.add("DUPLICATE_IMAGE_PENALTY");
        }
        String subCategory = token(match.garment().subCategoryCode());
        if (broadCategory && subCategories.contains(subCategory)) {
            value -= 0.12d;
            signals.add("DUPLICATE_SUBCATEGORY_PENALTY");
        }
        String color = diversityColorFamily(match.garment().colorPrimary());
        if (colors.getOrDefault(color, 0) >= 2) {
            value -= 0.04d;
            signals.add("REPEATED_COLOR_PENALTY");
        }
        return new DuplicatePenalty(value, List.copyOf(signals));
    }

    private static FashionCandidateScoreBreakdown scoreBreakdown(
            SemanticReferenceGarmentMatch match,
            WardrobeSearchCriteria criteria,
            double duplicatePenalty,
            List<String> penaltySignals,
            List<FashionUserPreference> preferences) {
        List<String> signals = new ArrayList<>();
        double semanticScore = Math.max(0d, score(match));
        signals.add(semanticScore > 0d ? "SEMANTIC_VECTOR" : "STRUCTURED_FALLBACK");
        double color = colorContribution(criteria, match.garment(), signals);
        double fit = fitContribution(criteria, match.garment(), signals);
        double style = tagContribution(expectedStyles(criteria), match.garment().styleTags(), 0.08d,
                "STYLE_MATCH", signals);
        double season = tagContribution(criteria.seasonTags(), match.garment().seasonTags(), 0.04d,
                "SEASON_MATCH", signals);
        double occasion = tagContribution(criteria.occasionTags(), match.garment().occasionTags(), 0.04d,
                "OCCASION_MATCH", signals);
        double fabric = fabricContribution(criteria, match.garment(), signals);
        double confidence = confidenceContribution(match.garment(), signals);
        double preference = preferenceContribution(match.garment(), preferences, signals) + EffectiveColorContext.effective().adjustment(match.garment());
        signals.addAll(penaltySignals);
        double total = semanticScore + color + fit + style + season + occasion + fabric + confidence
                + preference + duplicatePenalty;
        return new FashionCandidateScoreBreakdown(semanticScore, color, fit, style, season, occasion,
                fabric, confidence, preference, duplicatePenalty, total, signals);
    }

    private static double preferenceContribution(FashionReferenceGarment garment,
            List<FashionUserPreference> preferences, List<String> signals) {
        if (preferences == null || preferences.isEmpty()) return 0d;
        double weighted = 0d;
        double totalWeight = 0d;
        for (FashionUserPreference preference : preferences) {
            if (preference == null || VisualRecommendationContext.overridden(preference) || !FashionPreferenceScope.applies(preference.scopeType(),preference.scopeCode(),
                    garment.categoryCode(),garment.subCategoryCode())) continue;
            String dimension = token(preference.dimensionCode());
            String expected = token(preference.valueCode());
            if (expected.isBlank() || Set.of("UNKNOWN", "UNSPECIFIED", "NOT_APPLICABLE").contains(expected)) continue;
            Set<String> actual = preferenceValues(garment, dimension);
            if (actual.isEmpty() && !"FIT_DIRECTION".equals(dimension)) continue;
            double weight = preference.weight() == null ? 1d : preference.weight().doubleValue();
            double confidence = preference.confidence() == null ? 1d : preference.confidence().doubleValue();
            double effective = Math.max(0d, Math.min(100d, weight) * Math.min(1d, Math.max(0d, confidence)));
            if (effective == 0d) continue;
            boolean negative = "NEGATIVE".equalsIgnoreCase(preference.polarity());
            boolean match = "FIT_DIRECTION".equals(dimension)
                    ? FashionRecommendationPreferences.directionMatches(garment.fitCode(),preference.valueCode())
                    : negative && "COLOR".equals(dimension)
                        ? com.example.ykdsummer.fashion.domain.FashionVisualFeatures.preferenceColorMatches(preference,garment.colorPrimary(),garment.secondaryColors())
                        : actual.contains(expected);
            // A positive preference is evidence for a match. A negative preference only
            // penalizes the disliked attribute; absence of a positive fact is neutral.
            if (match) {
                double distance=1;
                if("FIT_DIRECTION".equals(dimension)) distance=Math.max(1,Math.abs(FashionPreferenceScope.fitOrder(garment.fitCode())
                        -FashionPreferenceScope.fitOrder(preference.valueCode().split("_",2)[1])));
                weighted += effective * (negative ? -1d : 1d) / distance;
                signals.add("USER_PREFERENCE_" + (negative ? "NEGATIVE_" : "POSITIVE_") + dimension);
            }
            totalWeight += effective;
        }
        if (totalWeight == 0d) return 0d;
        return Math.max(-0.12d, Math.min(0.12d, 0.12d * weighted / totalWeight));
    }

    private static Set<String> preferenceValues(FashionReferenceGarment garment, String dimension) {
        return switch (dimension) {
            case "CATEGORY" -> normalizedValues(garment.categoryCode(), garment.subCategoryCode());
            case "COLOR_TONE" -> normalizedValues(com.example.ykdsummer.fashion.domain.FashionVisualFeatures.colorTone(garment.colorPrimary()));
            case "COLOR" -> union(normalizedValues(garment.colorPrimary()),
                    FashionAttributeNormalizer.tokens(garment.secondaryColors() == null
                            ? List.of() : garment.secondaryColors()));
            case "FIT" -> normalizedValues(garment.fitCode());
            case "PATTERN" -> normalizedValues(garment.patternCode());
            case "STYLE" -> FashionAttributeNormalizer.tokens(garment.styleTags());
            case "FABRIC_APPEARANCE" -> Set.copyOf(com.example.ykdsummer.fashion.domain.FashionVisualFeatures.appearance(garment.attributesJson()));
            case "LENGTH","SLEEVE","LEG_SHAPE","SILHOUETTE" -> normalizedValues(com.example.ykdsummer.fashion.domain.FashionVisualFeatures.shape(garment).get(dimension));
            case "MATERIAL" -> FashionAttributeNormalizer.tokens(garment.materialTags());
            case "SEASON" -> FashionAttributeNormalizer.tokens(garment.seasonTags());
            case "OCCASION" -> FashionAttributeNormalizer.tokens(garment.occasionTags());
            default -> Set.of();
        };
    }

    private static Set<String> normalizedValues(String... values) {
        Set<String> result = new HashSet<>();
        if (values == null) return Set.of();
        for (String value : values) {
            String normalized = token(value);
            if (!normalized.isBlank()) result.add(normalized);
        }
        return Set.copyOf(result);
    }

    private static double fabricContribution(WardrobeSearchCriteria criteria,
            FashionReferenceGarment garment, List<String> signals) {
        double contribution = 0d;
        for (FashionQueryPredicate predicate : criteria.predicates()) {
            if (predicate.polarity() != FashionQueryPredicate.Polarity.INCLUDE
                    || predicate.strength() == FashionQueryPredicate.Strength.HARD) continue;
            if (predicate.attribute() == FashionQueryPredicate.Attribute.THICKNESS) {
                String actual = token(garment.thicknessCode());
                if (predicate.value().equals(actual)) {
                    contribution += 0.08d;
                    signals.add("THICKNESS_EXACT");
                } else if ("UNKNOWN".equals(actual)) {
                    contribution -= 0.015d;
                    signals.add("THICKNESS_UNKNOWN");
                } else {
                    contribution += thicknessConflictPenalty(predicate.value(), actual, signals);
                }
            } else if (predicate.attribute() == FashionQueryPredicate.Attribute.BREATHABILITY) {
                String actual = token(garment.breathabilityCode());
                if (predicate.value().equals(actual)) {
                    contribution += "HIGH".equals(actual) ? 0.06d : 0.05d;
                    signals.add("HIGH".equals(actual) ? "BREATHABILITY_HIGH" : "BREATHABILITY_EXACT");
                } else if ("UNKNOWN".equals(actual)) {
                    contribution -= 0.01d;
                    signals.add("BREATHABILITY_UNKNOWN");
                } else if ("HIGH".equals(predicate.value()) && "MEDIUM".equals(actual)) {
                    contribution += 0.02d;
                    signals.add("BREATHABILITY_MEDIUM");
                } else {
                    contribution -= 0.12d;
                    signals.add("BREATHABILITY_CONFLICT");
                }
            }
        }
        return contribution;
    }

    private static double thicknessConflictPenalty(String expected, String actual, List<String> signals) {
        double penalty = switch (expected + ":" + actual) {
            case "LIGHT:HEAVY", "HEAVY:LIGHT" -> -0.16d;
            case "LIGHT:MEDIUM", "MEDIUM:LIGHT", "MEDIUM:HEAVY", "HEAVY:MEDIUM" -> -0.08d;
            default -> -0.04d;
        };
        signals.add("THICKNESS_CONFLICT");
        return penalty;
    }

    private static double colorContribution(WardrobeSearchCriteria criteria, FashionReferenceGarment garment,
            List<String> signals) {
        String primary = token(garment.colorPrimary());
        Set<String> secondary = FashionAttributeNormalizer.tokens(garment.secondaryColors());
        double contribution = 0d;
        if (!criteria.color().isBlank()) {
            contribution += colorContribution(criteria.color(), FashionQueryPredicate.Strength.HARD,
                    primary, secondary, signals);
        }
        for (FashionQueryPredicate predicate : criteria.predicates()) {
            if (predicate.attribute() != FashionQueryPredicate.Attribute.COLOR
                    || predicate.polarity() != FashionQueryPredicate.Polarity.INCLUDE) continue;
            contribution += colorContribution(predicate.value(), predicate.strength(), primary, secondary, signals);
        }
        return contribution;
    }

    private static double colorContribution(String expected, FashionQueryPredicate.Strength strength,
            String primary, Set<String> secondary, List<String> signals) {
        String expectedToken = token(expected);
        Set<String> variants = scoreColorVariants(expectedToken);
        if (primary.equals(expectedToken)) {
            signals.add("COLOR_EXACT");
            return 0.08d;
        }
        if (variants.contains(primary)) {
            signals.add("COLOR_FAMILY_MATCH");
            return 0.04d;
        }
        if (secondary.stream().anyMatch(variants::contains)) {
            signals.add("COLOR_SECONDARY_MATCH");
            return 0.02d;
        }
        if (strength == FashionQueryPredicate.Strength.SOFT_FAMILY) {
            if ("UNKNOWN".equals(primary)) {
                signals.add("COLOR_UNKNOWN");
                return -0.015d;
            }
            if ("OFF_WHITE".equals(expectedToken) && Set.of("WHITE", "BEIGE", "LIGHT_KHAKI").contains(primary)) {
                signals.add("COLOR_NEAR_FAMILY");
                return 0.02d;
            }
            signals.add("COLOR_FAMILY_CONFLICT");
            return -0.18d;
        }
        return 0d;
    }

    private static Set<String> scoreColorVariants(String value) {
        return switch (token(value)) {
            case "GRAY_WHITE" -> union(FashionAttributeNormalizer.colorVariants("GRAY"),
                    FashionAttributeNormalizer.colorVariants("WHITE"));
            case "BLACK_GRAY" -> union(Set.of("BLACK"), FashionAttributeNormalizer.colorVariants("GRAY"));
            case "BLACK_WHITE" -> union(Set.of("BLACK"), FashionAttributeNormalizer.colorVariants("WHITE"));
            case "BLUE_WHITE" -> union(FashionAttributeNormalizer.colorVariants("BLUE"),
                    FashionAttributeNormalizer.colorVariants("WHITE"));
            default -> FashionAttributeNormalizer.colorVariants(value);
        };
    }

    private static double fitContribution(WardrobeSearchCriteria criteria, FashionReferenceGarment garment,
            List<String> signals) {
        Set<String> expected = new HashSet<>();
        if (!criteria.fitCode().isBlank()) expected.add(criteria.fitCode());
        criteria.predicates().stream()
                .filter(value -> value.attribute() == FashionQueryPredicate.Attribute.FIT
                        && value.polarity() == FashionQueryPredicate.Polarity.INCLUDE)
                .map(FashionQueryPredicate::value).forEach(expected::add);
        String actual = token(garment.fitCode());
        if (expected.contains(actual)) {
            signals.add("FIT_EXACT");
            return 0.06d;
        }
        if ((expected.contains("RELAXED") && "OVERSIZED".equals(actual))
                || (expected.contains("OVERSIZED") && "RELAXED".equals(actual))) {
            signals.add("FIT_FAMILY_MATCH");
            return 0.03d;
        }
        if (actual.isBlank() || "UNKNOWN".equals(actual)) {
            signals.add("FIT_UNKNOWN");
            return -0.01d;
        }
        signals.add("FIT_CONFLICT");
        return -0.06d;
    }

    private static Set<String> expectedStyles(WardrobeSearchCriteria criteria) {
        Set<String> result = new HashSet<>(criteria.styleTags());
        criteria.predicates().stream()
                .filter(value -> value.attribute() == FashionQueryPredicate.Attribute.STYLE
                        && value.polarity() == FashionQueryPredicate.Polarity.INCLUDE)
                .map(FashionQueryPredicate::value).forEach(result::add);
        return Set.copyOf(result);
    }

    private static double tagContribution(Set<String> expected, List<String> actualValues, double weight,
            String signal, List<String> signals) {
        if (expected == null || expected.isEmpty()) return 0d;
        Set<String> actual = FashionAttributeNormalizer.tokens(actualValues);
        long matched = expected.stream().filter(value -> styleOrTagMatches(value, actual)).count();
        if (matched == 0) {
            boolean known = actual.stream().anyMatch(value -> !"UNKNOWN".equals(value));
            if (known) {
                signals.add(signal.replace("_MATCH", "_CONFLICT"));
                return -weight * 0.5d;
            }
            return 0d;
        }
        signals.add(signal);
        return weight * ((double) matched / expected.size());
    }

    private static boolean styleOrTagMatches(String expected, Set<String> actual) {
        if ("ATHLEISURE".equals(token(expected))) {
            return actual.contains("ATHLEISURE") || actual.contains("SPORTY") || actual.contains("SPORT");
        }
        return actual.contains(token(expected));
    }

    private static double confidenceContribution(FashionReferenceGarment garment, List<String> signals) {
        if (garment.confidence() == null) return 0d;
        double confidence = Math.max(0d, Math.min(1d, garment.confidence().doubleValue()));
        if (confidence <= 0d) return 0d;
        signals.add("DATA_CONFIDENCE");
        return confidence * 0.03d;
    }

    private static Set<String> union(Set<String> left, Set<String> right) {
        Set<String> result = new HashSet<>(left);
        result.addAll(right);
        return Set.copyOf(result);
    }

    private static boolean better(SemanticReferenceGarmentMatch candidate,
            FashionCandidateScoreBreakdown candidateScore,
            SemanticReferenceGarmentMatch current,
            FashionCandidateScoreBreakdown currentScore) {
        if (current == null || currentScore == null) return true;
        int finalComparison = Double.compare(candidateScore.finalScore(), currentScore.finalScore());
        if (finalComparison != 0) return finalComparison > 0;
        int semanticComparison = Double.compare(score(candidate), score(current));
        if (semanticComparison != 0) return semanticComparison > 0;
        if (candidate.look().id() != current.look().id()) return candidate.look().id() < current.look().id();
        return candidate.garment().itemIndex() < current.garment().itemIndex();
    }

    /** Merge structured evidence only as a candidate pool; semantic hits stay first and hard filters still decide. */
    private static List<SemanticReferenceGarmentMatch> mergePool(
            List<SemanticReferenceGarmentMatch> semanticMatches,
            List<SemanticReferenceGarmentMatch> structuredPool) {
        Map<GarmentKey, SemanticReferenceGarmentMatch> merged = new LinkedHashMap<>();
        for (SemanticReferenceGarmentMatch match : semanticMatches) put(merged, match);
        for (SemanticReferenceGarmentMatch match : structuredPool) put(merged, match);
        return List.copyOf(merged.values());
    }

    private static void put(Map<GarmentKey, SemanticReferenceGarmentMatch> merged,
            SemanticReferenceGarmentMatch match) {
        if (match == null || match.look() == null || match.garment() == null) return;
        merged.putIfAbsent(new GarmentKey(match.look().id(), match.garment().itemIndex()), match);
    }

    /**
     * Re-checks the parent category after vector retrieval and structured merging.
     * This protects the public boundary if a stale or malformed vector payload
     * claims that a garment belongs to a sibling family.
     */
    private static boolean requestedCategoryMatches(WardrobeSearchCriteria criteria,
            FashionReferenceGarment garment) {
        if (criteria == null || criteria.categoryCodes().isEmpty() || garment == null) return true;
        String parent = token(garment.categoryCode());
        String subCategory = token(garment.subCategoryCode());
        if (criteria.categoryCodes().contains("TOP")) return "TOP".equals(parent);
        if (criteria.categoryCodes().contains("BOTTOM")) return "BOTTOM".equals(parent);
        if (criteria.categoryCodes().contains("OUTERWEAR")) return "OUTERWEAR".equals(parent);
        if (TOP_SUBCATEGORIES.contains(subCategory)) {
            return "TOP".equals(parent) && criteria.categoryCodes().contains(subCategory);
        }
        if (BOTTOM_SUBCATEGORIES.contains(subCategory)) {
            return "BOTTOM".equals(parent) && criteria.categoryCodes().contains(subCategory);
        }
        if (OUTERWEAR_SUBCATEGORIES.contains(subCategory)) {
            return "OUTERWEAR".equals(parent) && criteria.categoryCodes().contains(subCategory);
        }
        return criteria.categoryCodes().contains(parent) || criteria.categoryCodes().contains(subCategory);
    }

    /**
     * Decides whether a vector page is in the requested parent family before
     * deciding whether its exact subtype/attributes match. This lets the
     * structured lane recover an exact subtype that the vector page missed
     * (for example, SWEATPANTS among generic BOTTOM hits) without ever
     * relaxing the final hard predicate gate.
     */
    private static boolean requestedParentFamilyMatches(WardrobeSearchCriteria criteria,
            FashionReferenceGarment garment) {
        if (criteria == null || garment == null) return false;
        String parent = token(garment.categoryCode());
        Set<String> requested = criteria.categoryCodes();
        if (requested.contains("TOP") || requested.stream().anyMatch(TOP_SUBCATEGORIES::contains)) {
            return "TOP".equals(parent);
        }
        if (requested.contains("BOTTOM") || requested.contains("PANTS")
                || requested.stream().anyMatch(BOTTOM_SUBCATEGORIES::contains)) {
            return "BOTTOM".equals(parent);
        }
        if (requested.contains("OUTERWEAR")
                || requested.stream().anyMatch(OUTERWEAR_SUBCATEGORIES::contains)) {
            return "OUTERWEAR".equals(parent);
        }
        return requested.contains(parent);
    }

    private static int retrievalLimit(int limit) {
        return Math.min(50, Math.max(20, limit * 5));
    }

    private static double score(SemanticReferenceGarmentMatch match) {
        return match == null ? -1d : match.score();
    }

    private static String token(String value) {
        return value == null || value.isBlank() ? "UNKNOWN" : value.strip().toUpperCase(java.util.Locale.ROOT);
    }

    private static String normalizeSha256(String value) {
        return value == null ? "" : value.replaceAll("[^0-9a-fA-F]", "").toLowerCase(Locale.ROOT);
    }

    private FashionExternalCandidate candidate(SemanticReferenceGarmentMatch match) {
        FashionReferenceLook look = match.look();
        FashionReferenceGarment garment = match.garment();
        return new FashionExternalCandidate(
                "DATASET-" + look.referenceCode() + "-" + garment.itemIndex(),
                garment.displayName(), garment.categoryCode(), garment.subCategoryCode(), garment.targetGender(),
                garment.colorPrimary(), com.example.ykdsummer.fashion.domain.FashionColorPolicy.secondaryColors(garment), garment.styleTags(), garment.seasonTags(),
                garment.occasionTags(), garment.fitCode(), garment.patternCode(), garment.formalityLevel(),
                look.referenceCode(), look.id(), garment.itemIndex(), match.score(), garment.cutoutAssetId(),
                garment.cutoutAssetVersion(), garment.cutoutAssetMediaType(), garment.cutoutSourcePath(),
                garment.cutoutSha256(), com.example.ykdsummer.fashion.domain.FashionVisualFeatures.appearance(garment.attributesJson()),
                com.example.ykdsummer.fashion.domain.FashionVisualFeatures.shape(garment),
                com.example.ykdsummer.fashion.domain.FashionVisualFeatures.colorEvidence(garment.attributesJson()));
    }

    private static String query(FashionProductSearch search, WardrobeSearchCriteria criteria) {
        List<String> parts = new ArrayList<>();
        add(parts, positiveKeyword(search.keyword()));
        add(parts, categoryHint(search.categoryCode()));
        add(parts, search.color());
        add(parts, search.styleTag()); add(parts, search.seasonTag()); add(parts, search.occasionTag());
        add(parts, fitHint(search.fitCode()));
        if (criteria != null) {
            add(parts, categoryHints(criteria.categoryCodes()));
            add(parts, patternHint(criteria.patternCode()));
            add(parts, silhouetteHint(criteria.silhouetteCode()));
            add(parts, lengthHint(criteria.lengthCode()));
            add(parts, materialHint(criteria.material()));
        }
        return String.join("，", parts);
    }

    private static String positiveKeyword(String value) {
        String cleaned = safe(value);
        if (cleaned.isBlank()) return cleaned;
        return cleaned.replaceAll("(?:不要|不想要|不需要|排除|去掉|别要)\\s*(?:牛仔短裤|丹宁短裤|牛仔裤|丹宁裤|牛仔|丹宁|短裤|Polo衫|Polo|polo|夹克|卫衣|衬衫|T恤|T-shirt|tee)", "")
                .replaceAll("\\s+", " ").strip();
    }

    private static String categoryHint(String value) {
        return switch (token(value)) {
            case "TOP" -> "上衣";
            case "BOTTOM" -> "下装 裤子";
            case "OUTERWEAR" -> "外套";
            case "PANTS" -> "长裤 裤子";
            case "SHORTS" -> "短裤";
            case "SHOES" -> "鞋子";
            case "JACKET" -> "夹克";
            case "HOODIE" -> "连帽卫衣";
            case "SWEATSHIRT" -> "卫衣";
            case "POLO", "POLO_SHIRT" -> "Polo衫";
            case "T_SHIRT" -> "T恤";
            case "SHIRT" -> "衬衫";
            case "VEST", "TANK_TOP", "CAMISOLE" -> "背心 马甲";
            case "JEANS" -> "牛仔裤";
            case "DENIM_SHORTS" -> "牛仔短裤";
            case "CASUAL_PANTS" -> "休闲裤";
            case "CARGO_PANTS" -> "工装裤";
            case "TROUSERS" -> "西裤";
            default -> "";
        };
    }

    private static String categoryHints(Set<String> values) {
        if (values == null || values.isEmpty()) return "";
        return values.stream().map(FashionDatasetCandidateService::categoryHint)
                .filter(value -> !value.isBlank()).distinct().collect(java.util.stream.Collectors.joining(" "));
    }

    private static String fitHint(String value) {
        return switch (token(value)) {
            case "RELAXED" -> "宽松";
            case "OVERSIZED" -> "超宽松 oversize";
            case "SLIM" -> "修身";
            case "REGULAR" -> "合身 常规";
            default -> safe(value);
        };
    }

    private static String patternHint(String value) {
        return switch (token(value)) {
            case "CHECKED" -> "格纹 格子";
            case "STRIPED" -> "条纹";
            case "PRINT", "GRAPHIC" -> "印花 图案";
            case "SOLID" -> "纯色";
            default -> safe(value);
        };
    }

    private static String silhouetteHint(String value) {
        return switch (token(value)) {
            case "TAPERED" -> "窄脚 小脚 锥形";
            case "WIDE_LEG" -> "阔腿";
            case "STRAIGHT" -> "直筒";
            default -> safe(value);
        };
    }

    private static String lengthHint(String value) {
        return switch (token(value)) {
            case "CROPPED", "CROPPED_PANTS" -> "短款 九分 七分";
            case "LONG" -> "长款 长裤";
            case "EXTRA_LONG" -> "超长";
            default -> safe(value);
        };
    }

    private static String materialHint(String value) {
        return switch (token(value)) {
            case "DENIM" -> "牛仔 丹宁";
            case "COTTON" -> "棉质";
            case "WOOL" -> "羊毛";
            case "LEATHER" -> "皮革";
            case "LINEN" -> "亚麻";
            case "KNIT" -> "针织";
            default -> safe(value);
        };
    }

    private static void add(List<String> parts, String value) {
        if (value != null && !value.isBlank()) parts.add(value.strip());
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }

    private record GarmentKey(long lookId, int itemIndex) { }

    private record DuplicatePenalty(double value, List<String> signals) { }

    private record RerankResult(
            List<SemanticReferenceGarmentMatch> matches,
            Map<GarmentKey, FashionCandidateScoreBreakdown> breakdowns) { }

    private record FilteredMatches(
            List<SemanticReferenceGarmentMatch> hardMatched,
            int criteriaRejected,
            int categoryRejected) { }
}
