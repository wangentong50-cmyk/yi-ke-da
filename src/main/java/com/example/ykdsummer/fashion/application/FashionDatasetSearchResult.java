package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionQueryConflict;
import com.example.ykdsummer.fashion.domain.FashionStructuredSearchScan;
import java.util.List;
import java.util.Set;

/** Candidate page plus bounded diagnostics for retrieval evaluation and regression. */
public record FashionDatasetSearchResult(
        List<FashionExternalCandidate> candidates,
        String query,
        String criteriaSummary,
        int semanticHits,
        int semanticHardMatched,
        int structuredPoolHits,
        int hardMatched,
        int criteriaRejected,
        int categoryRejected,
        boolean usedStructuredPool,
        List<FashionCandidateRetrievalEvidence> retrievalEvidence,
        boolean semanticAvailable,
        int relaxedMatched,
        Set<String> appliedRelaxations,
        List<FashionQueryConflict> conflicts,
        List<FashionStructuredSearchScan> structuredScans
) {
    public int approximateColorCount(){return (int)candidates.stream().filter(FashionExternalCandidate::approximateColor).count();}
    public int exactColorCount(){return (int)candidates.stream().filter(c->"EXACT".equals(c.colorMatch().mode())).count();}
    public boolean structuredBudgetLimited(){return structuredScans.stream().anyMatch(s->Set.of("SCAN_LIMIT","TIME_LIMIT","IMAGE_CHECK_LIMIT").contains(s.completion()));}
    public FashionDatasetSearchResult(List<FashionExternalCandidate> candidates,String query,String criteriaSummary,
            int semanticHits,int semanticHardMatched,int structuredPoolHits,int hardMatched,int criteriaRejected,
            int categoryRejected,boolean usedStructuredPool,List<FashionCandidateRetrievalEvidence> retrievalEvidence,
            boolean semanticAvailable,int relaxedMatched,Set<String> appliedRelaxations,List<FashionQueryConflict> conflicts){
        this(candidates,query,criteriaSummary,semanticHits,semanticHardMatched,structuredPoolHits,hardMatched,
            criteriaRejected,categoryRejected,usedStructuredPool,retrievalEvidence,semanticAvailable,relaxedMatched,
            appliedRelaxations,conflicts,List.of());
    }
    /** Compatibility constructor for callers that do not need diagnostics. */
    public FashionDatasetSearchResult(
            List<FashionExternalCandidate> candidates,
            String query,
            String criteriaSummary,
            int semanticHits,
            int semanticHardMatched,
            int structuredPoolHits,
            int hardMatched,
            int criteriaRejected,
            int categoryRejected,
            boolean usedStructuredPool
    ) {
        this(candidates, query, criteriaSummary, semanticHits, semanticHardMatched,
                structuredPoolHits, hardMatched, criteriaRejected, categoryRejected,
                usedStructuredPool, List.of(), false, 0, Set.of(), List.of());
    }

    /** Compatibility constructor for callers using pre-conflict diagnostics. */
    public FashionDatasetSearchResult(
            List<FashionExternalCandidate> candidates,
            String query,
            String criteriaSummary,
            int semanticHits,
            int semanticHardMatched,
            int structuredPoolHits,
            int hardMatched,
            int criteriaRejected,
            int categoryRejected,
            boolean usedStructuredPool,
            List<FashionCandidateRetrievalEvidence> retrievalEvidence,
            boolean semanticAvailable,
            int relaxedMatched,
            Set<String> appliedRelaxations
    ) {
        this(candidates, query, criteriaSummary, semanticHits, semanticHardMatched,
                structuredPoolHits, hardMatched, criteriaRejected, categoryRejected,
                usedStructuredPool, retrievalEvidence, semanticAvailable, relaxedMatched,
                appliedRelaxations, List.of());
    }

    public FashionDatasetSearchResult {
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
        retrievalEvidence = retrievalEvidence == null ? List.of() : List.copyOf(retrievalEvidence);
        query = safe(query);
        criteriaSummary = safe(criteriaSummary);
        semanticHits = Math.max(0, semanticHits);
        semanticHardMatched = Math.max(0, semanticHardMatched);
        structuredPoolHits = Math.max(0, structuredPoolHits);
        hardMatched = Math.max(0, hardMatched);
        criteriaRejected = Math.max(0, criteriaRejected);
        categoryRejected = Math.max(0, categoryRejected);
        relaxedMatched = Math.max(0, relaxedMatched);
        appliedRelaxations = appliedRelaxations == null ? Set.of() : Set.copyOf(appliedRelaxations);
        conflicts = conflicts == null ? List.of() : List.copyOf(conflicts);
        structuredScans=structuredScans==null?List.of():List.copyOf(structuredScans);
    }

    public boolean requiresClarification() {
        return !conflicts.isEmpty();
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }
}
