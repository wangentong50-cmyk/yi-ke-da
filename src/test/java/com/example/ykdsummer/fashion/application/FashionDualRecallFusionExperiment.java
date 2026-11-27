package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionResolvedSearch;
import com.example.ykdsummer.fashion.domain.SemanticReferenceGarmentMatch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Test-only frozen-lane experiment. Production fusion is deliberately unchanged. */
final class FashionDualRecallFusionExperiment {
    private static final double RRF_K = 60d;
    private static final double KNOWLEDGE_SCORE_FACTOR = .95d;

    private FashionDualRecallFusionExperiment() { }

    /**
     * Rank-fuse the two already retrieved lanes, then admit at most {@code admissionLimit}.
     * The same .95 score treatment as production is retained so the comparison isolates
     * the new admission boundary rather than changing both admission and business scores.
     */
    static Result shortlist(List<SemanticReferenceGarmentMatch> original,
            List<SemanticReferenceGarmentMatch> knowledge, FashionResolvedSearch resolved,
            String targetCategory, int admissionLimit) {
        if (admissionLimit < 1) throw new IllegalArgumentException("admissionLimit must be positive");
        Map<Key, MutableEntry> entries = new LinkedHashMap<>();
        add(entries, original, resolved, targetCategory, true);
        add(entries, knowledge, resolved, targetCategory, false);
        List<MutableEntry> ranked = new ArrayList<>(entries.values());
        ranked.sort(Comparator.comparingDouble((MutableEntry e) -> e.rrf).reversed()
                .thenComparing(Comparator.comparingDouble((MutableEntry e) -> e.match.score()).reversed())
                .thenComparingLong(e -> e.match.look().id())
                .thenComparingInt(e -> e.match.garment().itemIndex()));
        int admitted = Math.min(admissionLimit, ranked.size());
        List<FusionEvidence> ranking = new ArrayList<>();
        for (int index = 0; index < ranked.size(); index++) {
            var entry = ranked.get(index);
            ranking.add(new FusionEvidence("DATASET-" + entry.match.look().referenceCode() + "-"
                    + entry.match.garment().itemIndex(), entry.originalRank, entry.knowledgeRank,
                    entry.rrf, entry.match.score(), index < admitted));
        }
        return new Result(ranked.stream().limit(admitted).map(e -> e.match).toList(),
                ranked.size(), ranked.size() - admitted,
                ranked.stream().limit(admitted).filter(e -> e.originalRank > 0 && e.knowledgeRank > 0).count(),
                List.copyOf(ranking));
    }

    private static void add(Map<Key, MutableEntry> entries,
            List<SemanticReferenceGarmentMatch> lane, FashionResolvedSearch resolved,
            String targetCategory, boolean original) {
        if (lane == null) return;
        int rank = 0;
        for (SemanticReferenceGarmentMatch match : lane) {
            if (match == null || match.look() == null || match.garment() == null) continue;
            // Both lanes use the same authoritative category and hard-condition gate.
            if (!targetCategory.equals(match.garment().categoryCode()) || !resolved.matches(match.garment())) continue;
            rank++;
            Key key = new Key(match.look().id(), match.garment().itemIndex());
            MutableEntry entry = entries.get(key);
            if (entry == null) {
                var scored = original ? match : new SemanticReferenceGarmentMatch(
                        match.look(), match.garment(), Math.max(0d, match.score()) * KNOWLEDGE_SCORE_FACTOR);
                entry = new MutableEntry(scored);
                entries.put(key, entry);
            }
            // Duplicate documents within one lane contribute only their first rank.
            if (original && entry.originalRank == 0) {
                entry.originalRank = rank;
                entry.rrf += 1d / (RRF_K + rank);
                entry.match = match;
            } else if (!original && entry.knowledgeRank == 0) {
                entry.knowledgeRank = rank;
                entry.rrf += 1d / (RRF_K + rank);
            }
        }
    }

    record Result(List<SemanticReferenceGarmentMatch> admitted, int eligibleUnion,
            int trimmed, long overlapAdmitted, List<FusionEvidence> ranking) { }
    record FusionEvidence(String candidateId, int originalRank, int knowledgeRank,
            double rrfScore, double businessVectorScore, boolean admitted) { }
    private record Key(long lookId, int itemIndex) { }
    private static final class MutableEntry {
        private SemanticReferenceGarmentMatch match;
        private int originalRank;
        private int knowledgeRank;
        private double rrf;
        private MutableEntry(SemanticReferenceGarmentMatch match) { this.match = match; }
    }
}
