package com.example.ykdsummer.ai.orchestration;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** Model-authored needs are advisory; only backend-supplied candidate facts may be ranked. */
public final class AgentExpertContract {
    private AgentExpertContract() { }
    public static final String VERSION = "expert-collaboration-v2";
    public enum Capability { RETRIEVAL_DIAGNOSTIC, STYLIST, CRITIC }
    public enum Mode { DIRECT, DETERMINISTIC_CHILDREN, SINGLE_LLM, LLM_CHILDREN }
    public enum Decision { PASS, REVISE, NEED_INFO, ABSTAIN }
    public enum Issue { NO_MATCH, INSUFFICIENT_NEW_CANDIDATES, STYLE_CONFLICT, COLOR_HARMONY,
        PROPORTION, EVIDENCE_MISSING, CONSTRAINT_CONFLICT }

    public static Set<Capability> capabilities(JsonNode node) {
        if (node == null || !node.isArray() || node.size() > 3) return Set.of();
        EnumSet<Capability> result = EnumSet.noneOf(Capability.class);
        for (JsonNode value : node) {
            if (!value.isTextual()) return Set.of();
            try { result.add(Capability.valueOf(value.asText())); }
            catch (IllegalArgumentException invalid) { return Set.of(); }
        }
        return Set.copyOf(result);
    }

    public record Intent(String action, String source, String targetSlot, JsonNode constraints,
            Set<Capability> capabilities) {
        public Intent {
            action = bounded(action, 80); source = bounded(source, 64); targetSlot = bounded(targetSlot, 64);
            constraints = constraints == null ? com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                    : constraints.deepCopy();
            if (constraints.toString().length() > 8000) throw new IllegalArgumentException("Expert constraints too large");
            capabilities = capabilities == null ? Set.of() : Set.copyOf(capabilities);
        }
        @Override public JsonNode constraints() { return constraints.deepCopy(); }
    }

    public record Candidate(String candidateId, String assetId, int assetVersion, String contentHash,
            String category, Map<String, Object> visualFacts) {
        public Candidate {
            candidateId = required(candidateId, 160); assetId = required(assetId, 160);
            contentHash = bounded(contentHash, 80); category = bounded(category, 80);
            if (assetVersion < 1) throw new IllegalArgumentException("Expert candidate requires actual asset version");
            visualFacts = visualFacts == null ? Map.of() : frozenMap(visualFacts);
        }
    }

    public record Request(String owner, String journeyId, String requestId, String planId, int revision,
            String origin, Intent intent, List<Candidate> candidates, Candidate retained,
            Set<String> excludedIds, int desiredCount) {
        public Request {
            owner = required(owner, 160); journeyId = bounded(journeyId, 128);
            requestId = required(requestId, 128); planId = bounded(planId, 128);
            if (revision < 0) throw new IllegalArgumentException("Invalid plan revision");
            origin = required(origin, 40); Objects.requireNonNull(intent);
            candidates = List.copyOf(candidates); excludedIds = Set.copyOf(excludedIds);
            if (candidates.size() > 60 || desiredCount < 1 || desiredCount > 12)
                throw new IllegalArgumentException("Invalid expert pool size");
            Set<String> seen = new HashSet<>();
            for (Candidate c : candidates) if (!seen.add(c.candidateId()) || excludedIds.contains(c.candidateId()))
                throw new IllegalArgumentException("Duplicate or excluded expert candidate");
        }
    }

    public record Result(List<String> candidateIds, String status, String inputHash, String runId,
            Mode mode, List<Capability> roles, List<Issue> issues, int modelCalls, int revisions) {
        public Result {
            candidateIds = List.copyOf(candidateIds); roles = List.copyOf(roles); issues = List.copyOf(issues);
        }
    }
    public static String bounded(String value, int limit) {
        String clean = value == null ? "" : value.replace('\u0000', ' ').strip();
        return clean.length() > limit ? clean.substring(0, limit) : clean;
    }
    private static Map<String,Object> frozenMap(Map<String,?> input) {
        Map<String,Object> result=new TreeMap<>();
        input.forEach((key,value)->result.put(required(key,80),freeze(value)));
        return Collections.unmodifiableMap(result);
    }
    private static Object freeze(Object value) {
        if(value instanceof Map<?,?> map) {
            Map<String,Object> values=new TreeMap<>();
            map.forEach((key,item)->values.put(required(String.valueOf(key),80),freeze(item)));
            return Collections.unmodifiableMap(values);
        }
        if(value instanceof Collection<?> list)return list.stream().map(AgentExpertContract::freeze).toList();
        if(value instanceof String text)return bounded(text,240);
        if(value instanceof Number||value instanceof Boolean)return value;
        throw new IllegalArgumentException("Unsupported expert fact");
    }
    private static String required(String value, int limit) {
        String clean = bounded(value, limit);
        if (clean.isBlank()) throw new IllegalArgumentException("Missing expert scope or reference");
        return clean;
    }
}
