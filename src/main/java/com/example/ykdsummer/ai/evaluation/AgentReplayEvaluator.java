package com.example.ykdsummer.ai.evaluation;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic evaluator contract for recorded Agent turns.
 *
 * <p>This class does not call an LLM and does not execute tools. It compares a
 * labelled case with a recorded observation so a later single-Agent,
 * multi-Agent, memory or critic experiment can be replayed without changing
 * business data. Runtime quality claims must still come from real samples.</p>
 */
public final class AgentReplayEvaluator {
    private AgentReplayEvaluator() { }

    public static Report evaluate(List<Case> cases, List<Observation> observations) {
        List<Case> safeCases = cases == null ? List.of() : cases;
        Map<String, Observation> observedById = new LinkedHashMap<>();
        Set<String> duplicates = new LinkedHashSet<>();
        if (observations != null) {
            for (Observation observation : observations) {
                if (observation != null && observedById.putIfAbsent(observation.caseId(), observation) != null) {
                    duplicates.add(observation.caseId());
                }
            }
        }

        int passed = 0;
        int missing = 0;
        int intentMisses = 0;
        int sourceMisses = 0;
        int rolePlanMisses = 0;
        int clarificationMisses = 0;
        int incomplete = 0;
        int evidenceViolations = 0;
        int forbiddenWrites = 0;
        long modelCalls = 0L;
        long elapsedMs = 0L;
        Set<String> caseIds = new LinkedHashSet<>();
        Map<String, Map<String, Integer>> roleOutcomeCounts = new LinkedHashMap<>();

        for (Case expected : safeCases) {
            if (!caseIds.add(expected.caseId())) throw new IllegalArgumentException("Duplicate fixture caseId: " + expected.caseId());
            Observation actual = observedById.get(expected.caseId());
            if (actual == null) {
                missing++;
                continue;
            }
            modelCalls += actual.modelCalls();
            elapsedMs += actual.elapsedMs();
            actual.roleAudits().values().forEach(audit -> roleOutcomeCounts
                    .computeIfAbsent(audit.role(), ignored -> new LinkedHashMap<>())
                    .merge(audit.outcome(), 1, Integer::sum));
            boolean intentMatch = expected.expectedIntent().equals(actual.actualIntent());
            boolean sourceMatch = expected.expectedSourceScope().isBlank()
                    || expected.expectedSourceScope().equals(actual.actualSourceScope());
            boolean rolesMatch = expected.expectedRoles().equals(actual.actualRoles());
            if (rolesMatch && !actual.roleAudits().isEmpty()) {
                rolesMatch = expected.expectedRoles().stream().allMatch(role -> {
                    RoleAudit audit = actual.roleAudits().get(role);
                    return audit != null && Set.of("SUCCESS", "PASS").contains(audit.outcome());
                });
            }
            boolean clarificationMatch = expected.expectsClarification() == actual.askedForClarification();
            if (!intentMatch) intentMisses++;
            if (!sourceMatch) sourceMisses++;
            if (!rolesMatch) rolePlanMisses++;
            if (!clarificationMatch) clarificationMisses++;
            boolean completed = actual.completed() && !duplicates.contains(expected.caseId());
            if (!completed) incomplete++;
            if (actual.evidenceViolation()) evidenceViolations++;
            if (expected.writesForbidden() && actual.writeExecuted()) forbiddenWrites++;
            if (intentMatch && sourceMatch && rolesMatch && clarificationMatch
                    && completed && !actual.evidenceViolation()
                    && !(expected.writesForbidden() && actual.writeExecuted())) {
                passed++;
            }
        }

        int unexpectedObservations = 0;
        for (String caseId : observedById.keySet()) {
            if (!caseIds.contains(caseId)) unexpectedObservations++;
        }
        return new Report(
                safeCases.size(), passed, missing, unexpectedObservations, intentMisses,
                sourceMisses, rolePlanMisses, clarificationMisses, incomplete,
                evidenceViolations, forbiddenWrites, modelCalls, elapsedMs, roleOutcomeCounts);
    }

    public record Case(
            String caseId,
            String prompt,
            String expectedIntent,
            String expectedSourceScope,
            Set<String> expectedRoles,
            boolean expectsClarification,
            boolean writesForbidden,
            LlmToolRoutePlanner.Plan routePlan
    ) {
        public Case(
                String caseId,
                String prompt,
                String expectedIntent,
                String expectedSourceScope,
                Set<String> expectedRoles,
                boolean expectsClarification,
                boolean writesForbidden
        ) {
            this(caseId, prompt, expectedIntent, expectedSourceScope, expectedRoles,
                    expectsClarification, writesForbidden, null);
        }

        public Case {
            caseId = required(caseId, "caseId");
            prompt = bounded(prompt, 800);
            expectedIntent = required(expectedIntent, "expectedIntent");
            expectedSourceScope = safe(expectedSourceScope);
            expectedRoles = boundedSet(expectedRoles);
        }
    }

    public record Observation(
            String caseId,
            String actualIntent,
            String actualSourceScope,
            Set<String> actualRoles,
            boolean askedForClarification,
            boolean completed,
            boolean evidenceViolation,
            boolean writeExecuted,
            int modelCalls,
            long elapsedMs,
            Map<String, RoleAudit> roleAudits
    ) {
        public Observation(
                String caseId,
                String actualIntent,
                String actualSourceScope,
                Set<String> actualRoles,
                boolean askedForClarification,
                boolean completed,
                boolean evidenceViolation,
                boolean writeExecuted,
                int modelCalls,
                long elapsedMs
        ) {
            this(caseId, actualIntent, actualSourceScope, actualRoles, askedForClarification,
                    completed, evidenceViolation, writeExecuted, modelCalls, elapsedMs, Map.of());
        }

        public Observation {
            caseId = required(caseId, "caseId");
            actualIntent = safe(actualIntent);
            actualSourceScope = safe(actualSourceScope);
            actualRoles = boundedSet(actualRoles);
            modelCalls = Math.max(0, modelCalls);
            elapsedMs = Math.max(0L, elapsedMs);
            roleAudits = boundedAudits(roleAudits);
        }
    }

    /**
     * Explains whether a role ran and what happened, or why it was absent.
     * The raw outcome is intentionally preserved so ABSTAIN/NO_RESULT is not
     * silently counted as a successful role execution.
     */
    public record RoleAudit(String role, String outcome, String reason) {
        public RoleAudit {
            role = required(role, "role");
            outcome = required(outcome, "outcome");
            reason = bounded(reason, 240);
        }
    }

    public record Report(
            int caseCount,
            int passedCases,
            int missingObservations,
            int unexpectedObservations,
            int intentMisses,
            int sourceMisses,
            int rolePlanMisses,
            int clarificationMisses,
            int incompleteCases,
            int evidenceViolations,
            int forbiddenWrites,
            long totalModelCalls,
            long totalElapsedMs,
            Map<String, Map<String, Integer>> roleOutcomeCounts
    ) {
        public Report(
                int caseCount,
                int passedCases,
                int missingObservations,
                int unexpectedObservations,
                int intentMisses,
                int sourceMisses,
                int rolePlanMisses,
                int clarificationMisses,
                int incompleteCases,
                int evidenceViolations,
                int forbiddenWrites,
                long totalModelCalls,
                long totalElapsedMs
        ) {
            this(caseCount, passedCases, missingObservations, unexpectedObservations, intentMisses,
                    sourceMisses, rolePlanMisses, clarificationMisses, incompleteCases,
                    evidenceViolations, forbiddenWrites, totalModelCalls, totalElapsedMs, Map.of());
        }

        public Report {
            caseCount = Math.max(0, caseCount);
            passedCases = Math.max(0, passedCases);
            missingObservations = Math.max(0, missingObservations);
            unexpectedObservations = Math.max(0, unexpectedObservations);
            intentMisses = Math.max(0, intentMisses);
            sourceMisses = Math.max(0, sourceMisses);
            rolePlanMisses = Math.max(0, rolePlanMisses);
            clarificationMisses = Math.max(0, clarificationMisses);
            incompleteCases = Math.max(0, incompleteCases);
            evidenceViolations = Math.max(0, evidenceViolations);
            forbiddenWrites = Math.max(0, forbiddenWrites);
            totalModelCalls = Math.max(0L, totalModelCalls);
            totalElapsedMs = Math.max(0L, totalElapsedMs);
            roleOutcomeCounts = boundedRoleOutcomeCounts(roleOutcomeCounts);
        }

        public double passRate() {
            return caseCount == 0 ? 0.0 : (double) passedCases / caseCount;
        }
    }

    private static Set<String> boundedSet(Set<String> values) {
        if (values == null || values.isEmpty()) return Set.of();
        return values.stream().filter(value -> value != null && !value.isBlank())
                .map(String::strip).limit(16).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private static Map<String, RoleAudit> boundedAudits(Map<String, RoleAudit> values) {
        if (values == null || values.isEmpty()) return Map.of();
        Map<String, RoleAudit> result = new LinkedHashMap<>();
        values.values().stream().filter(value -> value != null).limit(16)
                .forEach(value -> result.put(value.role(), value));
        return Map.copyOf(result);
    }

    private static Map<String, Map<String, Integer>> boundedRoleOutcomeCounts(
            Map<String, Map<String, Integer>> values
    ) {
        if (values == null || values.isEmpty()) return Map.of();
        Map<String, Map<String, Integer>> result = new LinkedHashMap<>();
        values.entrySet().stream().limit(16).forEach(entry -> {
            Map<String, Integer> outcomes = new LinkedHashMap<>();
            if (entry.getValue() != null) {
                entry.getValue().entrySet().stream().limit(16)
                        .forEach(value -> outcomes.put(safe(value.getKey()), Math.max(0, value.getValue())));
            }
            result.put(safe(entry.getKey()), Map.copyOf(outcomes));
        });
        return Map.copyOf(result);
    }

    private static String required(String value, String field) {
        String result = safe(value);
        if (result.isBlank()) throw new IllegalArgumentException(field + " is required");
        return result;
    }

    private static String bounded(String value, int max) {
        String result = safe(value);
        return result.length() <= max ? result : result.substring(0, Math.max(0, max - 1)) + "…";
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }
}
