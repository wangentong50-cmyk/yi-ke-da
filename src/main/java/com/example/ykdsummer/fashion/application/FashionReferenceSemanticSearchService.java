package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.config.FashionSemanticProperties;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import com.example.ykdsummer.fashion.domain.FashionAttributeNormalizer;
import com.example.ykdsummer.fashion.domain.SemanticReferenceMatch;
import com.example.ykdsummer.fashion.domain.SemanticReferenceGarmentMatch;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;
import com.example.ykdsummer.fashion.persistence.FashionReferenceRepository;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(
        name = {"app.persistence.enabled", "app.fashion.semantic.enabled", "app.fashion.reference.enabled"},
        havingValue = "true")
public class FashionReferenceSemanticSearchService {
    private static final Logger log = LoggerFactory.getLogger(FashionReferenceSemanticSearchService.class);
    private final FashionReferenceRepository repository;
    private final VectorStore vectorStore;
    private final FashionSemanticProperties properties;
    private final FashionReferenceVectorDocumentFactory manifests=new FashionReferenceVectorDocumentFactory();
    private boolean currentDocument(Document hit,FashionReferenceLook look){
        if(look==null)return false;
        var m=hit.getMetadata();
        if(!m.containsKey("sourceContentHash"))return !properties.isStrictReferenceVersion();
        return manifests.contentHash(look).equals(m.get("sourceContentHash"))
            &&properties.getEmbeddingModel().equals(m.get("embeddingModel"))
            &&String.valueOf(properties.getEmbeddingDimensions()).equals(String.valueOf(m.get("embeddingDimensions")))
            &&FashionAnnotationGovernance.VERSION.equals(m.get("taxonomyVersion"));
    }

    public FashionReferenceSemanticSearchService(FashionReferenceRepository repository,
            @Qualifier("fashionVectorStore") VectorStore vectorStore, FashionSemanticProperties properties) {
        this.repository = repository;
        this.vectorStore = vectorStore;
        this.properties = properties;
    }

    public List<SemanticReferenceMatch> search(String query, WardrobeSearchCriteria criteria, int limit) {
        int bounded = Math.max(1, Math.min(limit, 20));
        WardrobeSearchCriteria effective = criteria == null
                ? WardrobeSearchCriteria.from(null, null, List.of(), null, null, List.of(), List.of(), null) : criteria;
        String cleaned = query == null ? "" : query.replace('\0', ' ').strip();
        if (cleaned.isBlank()) return fallback(effective, bounded);
        try {
            int topK = Math.min(100, Math.max(bounded, bounded * properties.getCandidateMultiplier()));
            List<Document> hits = vectorStore.similaritySearch(SearchRequest.builder().query(cleaned).topK(topK)
                    .similarityThreshold(properties.getSimilarityThreshold())
                    .filterExpression(FashionQdrantFilters.expression("scope == 'PUBLIC_REFERENCE' && entityType == 'REFERENCE_LOOK'")).build());
            Map<Long, Double> scores = new LinkedHashMap<>();
            hits.forEach(hit -> {
                Long id = number(hit.getMetadata().get("referenceLookId"));
                if (id != null) scores.putIfAbsent(id, hit.getScore() == null ? 0d : hit.getScore());
            });
            List<SemanticReferenceMatch> result = scores.entrySet().stream().map(entry -> repository.findById(entry.getKey())
                            .filter(look -> "ACTIVE".equals(look.status()) && effective.matches(look) && EffectiveColorContext.effective().acceptsOutfit(look.garments()))
                            .filter(look->hits.stream().anyMatch(hit->java.util.Objects.equals(number(hit.getMetadata().get("referenceLookId")),look.id())&&currentDocument(hit,look)))
                            .map(look -> new SemanticReferenceMatch(look, entry.getValue())).orElse(null))
                    .filter(java.util.Objects::nonNull).limit(bounded).toList();
            if(result.size()<bounded){
                var merged=new java.util.ArrayList<SemanticReferenceMatch>(result);
                var seen=new java.util.HashSet<Long>(result.stream().map(m->m.look().id()).toList());
                for(var extra:fallback(effective,bounded))if(merged.size()<bounded&&seen.add(extra.look().id()))merged.add(extra);
                result=List.copyOf(merged);
            }
            return result;
        } catch (RuntimeException failure) {
            log.warn("Public fashion semantic search unavailable, using MySQL filters: {}", failure.toString());
            return fallback(effective, bounded);
        }
    }

    public List<SemanticReferenceGarmentMatch> searchGarments(
            String query, WardrobeSearchCriteria criteria, int limit
    ) {
        int bounded = Math.max(1, Math.min(limit, 50));
        WardrobeSearchCriteria effective = criteria == null
                ? WardrobeSearchCriteria.from(null, null, List.of(), null, null, List.of(), List.of(), null) : criteria;
        String cleaned = query == null ? "" : query.replace('\0', ' ').strip();
        if (cleaned.isBlank()) return garmentFallback(effective, bounded);
        try {
            int topK = Math.min(200, Math.max(bounded, bounded * properties.getCandidateMultiplier()));
            List<Document> hits = vectorStore.similaritySearch(SearchRequest.builder().query(cleaned).topK(topK)
                    .similarityThreshold(properties.getSimilarityThreshold())
                    .filterExpression(FashionQdrantFilters.expression(garmentFilter(effective))).build());
            Map<GarmentKey, Double> scores = new LinkedHashMap<>();
            hits.forEach(hit -> {
                Long lookId = number(hit.getMetadata().get("referenceLookId"));
                Long itemIndex = number(hit.getMetadata().get("itemIndex"));
                if (lookId != null && itemIndex != null) {
                    scores.putIfAbsent(new GarmentKey(lookId, itemIndex.intValue()),
                            hit.getScore() == null ? 0d : hit.getScore());
                }
            });
            Map<Long, FashionReferenceLook> looks = repository.findActiveByIds(
                    scores.keySet().stream().map(GarmentKey::lookId).distinct().toList()).stream()
                    .collect(java.util.stream.Collectors.toMap(FashionReferenceLook::id, value -> value));
            List<SemanticReferenceGarmentMatch> result = scores.entrySet().stream().map(entry -> {
                        FashionReferenceLook look = looks.get(entry.getKey().lookId());
                        if (look == null || hits.stream().noneMatch(hit->java.util.Objects.equals(number(hit.getMetadata().get("referenceLookId")),look.id())
                            &&java.util.Objects.equals(number(hit.getMetadata().get("itemIndex")),(long)entry.getKey().itemIndex())&&currentDocument(hit,look))) return null;
                        return look.garments().stream()
                                .filter(garment -> garment.itemIndex() == entry.getKey().itemIndex())
                                .filter(effective::matches).filter(EffectiveColorContext::accepts).findFirst()
                                .map(garment -> new SemanticReferenceGarmentMatch(look, garment, entry.getValue()))
                                .orElse(null);
                    })
                    .filter(java.util.Objects::nonNull).limit(bounded).toList();
            return result;
        } catch (RuntimeException failure) {
            log.warn("Public garment semantic search unavailable, using MySQL filters: {}", failure.toString());
            return garmentFallback(effective, bounded);
        }
    }

    /**
     * Returns the raw vector page as well as the rows that pass the resolved
     * hard criteria.  This method intentionally uses only the source/entity
     * Qdrant filter so a caller can distinguish "not recalled" from
     * "recalled then rejected".  The legacy searchGarments method keeps its
     * narrower payload filter for existing callers.
     */
    public GarmentSearchResult searchGarmentsWithDiagnostics(
            String query, WardrobeSearchCriteria criteria, int limit
    ) {
        return searchGarmentLane(query, criteria, limit, false);
    }

    /** Production lane narrows only predicates that the existing payload can express losslessly. */
    public GarmentSearchResult searchQualifiedGarments(String query, WardrobeSearchCriteria criteria, int limit) {
        return searchGarmentLane(query, criteria, limit, true);
    }

    private GarmentSearchResult searchGarmentLane(String query, WardrobeSearchCriteria criteria, int limit, boolean qualified) {
        int bounded = Math.max(1, Math.min(limit, 50));
        WardrobeSearchCriteria effective = criteria == null
                ? WardrobeSearchCriteria.from(null, null, List.of(), null, null, List.of(), List.of(), null) : criteria;
        String cleaned = query == null ? "" : query.replace('\0', ' ').strip();
        if (cleaned.isBlank()) {
            List<SemanticReferenceGarmentMatch> fallback = garmentFallback(effective, bounded);
            return new GarmentSearchResult(fallback, fallback, 0, false);
        }
        try {
            int topK = Math.min(200, Math.max(bounded, bounded * properties.getCandidateMultiplier()));
            List<Document> hits = vectorStore.similaritySearch(SearchRequest.builder().query(cleaned).topK(topK)
                    .similarityThreshold(properties.getSimilarityThreshold())
                    .filterExpression(FashionQdrantFilters.expression(qualified ? qualifiedGarmentFilter(effective) : baseGarmentFilter())).build());
            Map<GarmentKey, Double> scores = new LinkedHashMap<>();
            hits.forEach(hit -> {
                Long lookId = number(hit.getMetadata().get("referenceLookId"));
                Long itemIndex = number(hit.getMetadata().get("itemIndex"));
                if (lookId != null && itemIndex != null) {
                    scores.putIfAbsent(new GarmentKey(lookId, itemIndex.intValue()),
                            hit.getScore() == null ? 0d : hit.getScore());
                }
            });
            Map<Long, FashionReferenceLook> looks = repository.findActiveByIds(
                    scores.keySet().stream().map(GarmentKey::lookId).distinct().toList()).stream()
                    .collect(java.util.stream.Collectors.toMap(FashionReferenceLook::id, value -> value));
            List<SemanticReferenceGarmentMatch> raw = scores.entrySet().stream().map(entry -> {
                        FashionReferenceLook look = looks.get(entry.getKey().lookId());
                        if (look == null || hits.stream().noneMatch(hit->java.util.Objects.equals(number(hit.getMetadata().get("referenceLookId")),look.id())
                            &&java.util.Objects.equals(number(hit.getMetadata().get("itemIndex")),(long)entry.getKey().itemIndex())&&currentDocument(hit,look))) return null;
                        return look.garments().stream()
                                .filter(garment -> garment.itemIndex() == entry.getKey().itemIndex())
                                .findFirst()
                                .map(garment -> new SemanticReferenceGarmentMatch(look, garment, entry.getValue()))
                                .orElse(null);
                    })
                    .filter(java.util.Objects::nonNull).toList();
            int versionAccepted = raw.size();
            var allHard = raw.stream().filter(match -> effective.matchesHard(match.garment())&&EffectiveColorContext.accepts(match.garment())).toList();
            var diagnostics = new VectorDiagnostics(properties.getCollectionName(), "LIVE_VECTOR", hits.size(),
                    scores.size(), versionAccepted, scores.size() - versionAccepted, versionAccepted - allHard.size());
            if (!qualified) raw = raw.stream().limit(bounded).toList();
            List<SemanticReferenceGarmentMatch> hard = (qualified ? allHard : raw.stream()
                    .filter(match -> effective.matchesHard(match.garment())).toList()).stream().limit(bounded).toList();
            if (qualified) raw = hard;
            GarmentSearchResult result = new GarmentSearchResult(raw, hard, scores.size(), true, diagnostics);
            return result;
        } catch (RuntimeException failure) {
            log.warn("Public garment diagnostic search unavailable: {}", failure.toString());
            GarmentSearchResult result = new GarmentSearchResult(List.of(), List.of(), 0, false,
                    new VectorDiagnostics(properties.getCollectionName(), "UNAVAILABLE", 0, 0, 0, 0, 0));
            return result;
        }
    }

    private List<SemanticReferenceMatch> fallback(WardrobeSearchCriteria criteria, int limit) {
        return repository.activeLooks(2000).stream().filter(criteria::matches).filter(look->EffectiveColorContext.effective().acceptsOutfit(look.garments()))
                .limit(limit).map(look -> new SemanticReferenceMatch(look, -1d)).toList();
    }
    private List<SemanticReferenceGarmentMatch> garmentFallback(WardrobeSearchCriteria criteria, int limit) {
        return repository.activeLooks(2000).stream()
                .flatMap(look -> look.garments().stream()
                        .filter(criteria::matchesHard).filter(EffectiveColorContext::accepts)
                        .map(garment -> new SemanticReferenceGarmentMatch(look, garment, -1d)))
                .limit(limit).toList();
    }
















    private static String garmentFilter(WardrobeSearchCriteria criteria) {
        String base = baseGarmentFilter();
        if (criteria == null) return base;
        Set<String> allowedSubCategories = Set.of(
                "T_SHIRT", "SHIRT", "BLOUSE", "KNITWEAR", "SWEATER", "POLO", "POLO_SHIRT", "KNIT_TOP",
                "CARDIGAN", "HOODIE", "SWEATSHIRT", "VEST", "TANK_TOP", "CAMISOLE", "OVERSHIRT",
                "OTHER_TOP", "UNKNOWN_TOP", "JACKET", "DENIM_JACKET", "LEATHER_JACKET", "BLAZER",
                "TRENCH_COAT", "COAT", "DOWN_JACKET", "PUFFER_JACKET", "WINDBREAKER", "OTHER_OUTERWEAR",
                "UNKNOWN_OUTERWEAR", "JEANS", "STRAIGHT_PANTS", "SKIRT", "CASUAL_PANTS", "CARGO_PANTS",
                "TROUSERS", "SWEATPANTS", "LEGGINGS", "SHORTS", "DENIM_SHORTS", "OTHER_BOTTOM",
                "UNKNOWN_BOTTOM", "SNEAKERS", "LOAFERS", "DRESS", "BAG");
        String positiveFilter;
        if (criteria.categoryCodes().contains("TOP")) positiveFilter = "categoryCode == 'TOP'";
        else if (criteria.categoryCodes().contains("BOTTOM")) positiveFilter = "categoryCode == 'BOTTOM'";
        else if (criteria.categoryCodes().contains("OUTERWEAR")) positiveFilter = "categoryCode == 'OUTERWEAR'";
        else if (criteria.categoryCodes().isEmpty()) positiveFilter = "";
        else positiveFilter = criteria.categoryCodes().stream()
                .filter(allowedSubCategories::contains)
                .sorted()
                .map(value -> "subCategoryCode == '" + value + "'")
                .collect(Collectors.joining(" || "));
        StringBuilder filter = new StringBuilder(base);
        if (!positiveFilter.isBlank()) {
            filter.append(" && ").append(positiveFilter.contains(" || ") ? "(" + positiveFilter + ")" : positiveFilter);
        }
        String excludedSubCategories = criteria.excludedCategoryCodes().stream()
                .filter(allowedSubCategories::contains)
                .sorted()
                .map(value -> "subCategoryCode != '" + value + "'")
                .collect(Collectors.joining(" && "));
        if (!excludedSubCategories.isBlank()) filter.append(" && ").append(excludedSubCategories);
        Set<String> allowedColors = com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.shades().keySet().stream()
            .flatMap(c->com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.variants("EXACT:"+c).stream())
            .collect(Collectors.toSet());
        Set<String> excludedColorValues = criteria.excludedColors().stream()
                .flatMap(value -> FashionAttributeNormalizer.colorVariants(value).stream())
                .collect(Collectors.toSet());
        String excludedColors = excludedColorValues.stream()
                .filter(allowedColors::contains)
                .sorted()
                .map(value -> "colorPrimary != '" + value + "'")
                .collect(Collectors.joining(" && "));
        if (!excludedColors.isBlank()) filter.append(" && ").append(excludedColors);
        if (!criteria.color().isBlank()) {
            String positiveColors = FashionAttributeNormalizer.colorVariants(criteria.color()).stream()
                    .filter(allowedColors::contains)
                    .sorted()
                    .map(value -> "colorPrimary == '" + value + "'")
                    .collect(Collectors.joining(" || "));
            if (!positiveColors.isBlank()) {
                filter.append(" && ").append(positiveColors.contains(" || ")
                        ? "(" + positiveColors + ")" : positiveColors);
            }
        }
        return filter.toString();
    }

    private static String baseGarmentFilter() {
        return "scope == 'PUBLIC_REFERENCE' && entityType == 'REFERENCE_GARMENT'";
    }

    static String qualifiedGarmentFilter(WardrobeSearchCriteria criteria) {
        Set<String> categories = new java.util.TreeSet<>();
        if (criteria.predicates().isEmpty()) categories.addAll(criteria.categoryCodes());
        else criteria.predicates().stream()
            .filter(p -> p.attribute() == com.example.ykdsummer.fashion.domain.FashionQueryPredicate.Attribute.CATEGORY
                && p.polarity() == com.example.ykdsummer.fashion.domain.FashionQueryPredicate.Polarity.INCLUDE
                && p.strength() == com.example.ykdsummer.fashion.domain.FashionQueryPredicate.Strength.HARD)
            .forEach(p -> categories.addAll(WardrobeSearchCriteria.categories(p.value())));
        if (categories.contains("POLO")) categories.add("POLO_SHIRT");
        String narrowed = categories.stream().filter(value -> value.matches("[A-Z_]{1,40}"))
            .map(value -> "(categoryCode == '" + value + "' || subCategoryCode == '" + value + "')")
            .collect(Collectors.joining(" || "));
        // Secondary colors are not indexed by older payloads. Keep color/fit/style checks in SQL/final filtering.
        return baseGarmentFilter() + (narrowed.isBlank() ? "" : " && (" + narrowed + ")");
    }
    private static Long number(Object value) {
        try { return value == null ? null : Long.parseLong(value.toString()); }
        catch (NumberFormatException ignored) { return null; }
    }
    private record GarmentKey(long lookId, int itemIndex) { }

    /** Counts are recorded before page truncation and are not confused with SQL supplement rows. */
    public record VectorDiagnostics(String collection, String execution, int returnedDocuments,
            int mappedGarments, int versionAccepted, int provenanceRejected, int hardCriteriaRejected) {
        VectorDiagnostics fromCache() { return new VectorDiagnostics(collection, "QUERY_CACHE", returnedDocuments,
                mappedGarments, versionAccepted, provenanceRejected, hardCriteriaRejected); }
        static VectorDiagnostics unknown() { return new VectorDiagnostics("", "NOT_RECORDED", 0, 0, 0, 0, 0); }
    }

    public record GarmentSearchResult(
            List<SemanticReferenceGarmentMatch> rawMatches,
            List<SemanticReferenceGarmentMatch> hardMatches,
            int vectorHits,
            boolean semanticAvailable,
            VectorDiagnostics diagnostics
    ) {
        public GarmentSearchResult(List<SemanticReferenceGarmentMatch> rawMatches,
                List<SemanticReferenceGarmentMatch> hardMatches, int vectorHits, boolean semanticAvailable) {
            this(rawMatches, hardMatches, vectorHits, semanticAvailable, VectorDiagnostics.unknown());
        }
        public GarmentSearchResult {
            rawMatches = rawMatches == null ? List.of() : List.copyOf(rawMatches);
            hardMatches = hardMatches == null ? List.of() : List.copyOf(hardMatches);
            vectorHits = Math.max(0, vectorHits);
            diagnostics = diagnostics == null ? VectorDiagnostics.unknown() : diagnostics;
        }
    }
}
