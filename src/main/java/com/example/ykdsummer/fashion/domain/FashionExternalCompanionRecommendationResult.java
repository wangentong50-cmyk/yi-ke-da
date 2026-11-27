package com.example.ykdsummer.fashion.domain;

import java.util.List;

/** Evidence-bearing result for finding the other half of a real external candidate. */
public record FashionExternalCompanionRecommendationResult(
        String recommendationId,
        FashionExternalCandidate anchor,
        String targetCategoryCode,
        FashionExternalScenarioContext scenario,
        String semanticQuery,
        List<Option> options,
        int semanticHits,
        int hardMatched,
        List<FashionStructuredSearchScan> structuredScans
) {
    public FashionExternalCompanionRecommendationResult(String id,FashionExternalCandidate anchor,String target,
            FashionExternalScenarioContext scenario,String query,List<Option> options,int hits,int matched) {
        this(id,anchor,target,scenario,query,options,hits,matched,List.of());
    }
    public FashionExternalCompanionRecommendationResult {
        recommendationId = safe(recommendationId);
        targetCategoryCode = safe(targetCategoryCode);
        semanticQuery = safe(semanticQuery);
        scenario = scenario == null ? new FashionExternalScenarioContext(null, null, null,
                List.of(), List.of(), List.of(), null) : scenario;
        options = options == null ? List.of() : options.stream().filter(option -> option != null).toList();
        semanticHits = Math.max(0, semanticHits);
        hardMatched = Math.max(0, hardMatched);
        structuredScans=structuredScans==null?List.of():List.copyOf(structuredScans);
    }

    public boolean hasOptions() {
        return !options.isEmpty();
    }

    public record Option(
            int rank,
            FashionExternalCandidate candidate,
            double score,
            boolean sameLookEvidence,
            List<String> evidence
    ) {
        public Option {
            rank = Math.max(1, rank);
            score = Double.isFinite(score) ? score : 0d;
            evidence = evidence == null ? List.of() : evidence.stream()
                    .filter(value -> value != null && !value.isBlank()).toList();
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').replace('\n', ' ').strip();
    }
}
