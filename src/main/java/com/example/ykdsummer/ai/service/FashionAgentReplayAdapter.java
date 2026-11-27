package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.evaluation.AgentReplayEvaluator;
import com.example.ykdsummer.ai.evaluation.AgentReplayRunner;
import com.example.ykdsummer.ai.orchestration.AgentToolCatalog;
import com.example.ykdsummer.ai.orchestration.AgentTaskContract;
import com.example.ykdsummer.ai.model.ConversationMessage;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Offline adapter for explicit structured route fixtures. It never infers
 * intent from fixture wording; the optional orchestrator form drives the real
 * read-only child delegation path with a mocked/local ChatModel supplied by
 * the caller. Both forms share the same shadow write fence.
 */
public final class FashionAgentReplayAdapter {
    private final FashionMultiAgentOrchestrator orchestrator;
    private final Set<String> availableTools;

    public FashionAgentReplayAdapter() {
        this(null, AgentToolCatalog.names());
    }

    public FashionAgentReplayAdapter(FashionMultiAgentOrchestrator orchestrator) {
        this(orchestrator, AgentToolCatalog.names());
    }

    FashionAgentReplayAdapter(FashionMultiAgentOrchestrator orchestrator, Set<String> availableTools) {
        this.orchestrator = orchestrator;
        this.availableTools = availableTools == null ? Set.of() : Set.copyOf(availableTools);
    }

    public AgentReplayEvaluator.Observation observe(
            AgentReplayEvaluator.Case testCase,
            AgentReplayRunner.ShadowExecution execution
    ) {
        String prompt = testCase == null ? "" : testCase.prompt();
        LlmToolRoutePlanner.Plan plan = testCase == null ? null : testCase.routePlan();
        if (plan == null) {
            return new AgentReplayEvaluator.Observation(
                    testCase == null ? "missing-case" : testCase.caseId(),
                    "UNPLANNED", "", Set.of(), false, false, false, false, 0, 0, Map.of());
        }
        if ("RECOVERY".equalsIgnoreCase(plan.intent())) {
            return new AgentReplayEvaluator.Observation(
                    testCase.caseId(), "RECOVERY", "", Set.of(), false,
                    true, false, false, 0, 0, Map.of());
        }
        var analysis = FashionIntentAnalyzer.analyze(plan);
        if (orchestrator != null && analysis.intent() == FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT
                && !analysis.needsClarification()) {
            return observeOrchestrated(testCase, execution, prompt, analysis);
        }
        Set<String> roles = rolesFor(analysis);
        boolean clarification = analysis.needsClarification();
        java.util.concurrent.atomic.AtomicBoolean writeExecuted = new java.util.concurrent.atomic.AtomicBoolean();
        if (analysis.intent() == FashionIntentAnalyzer.Intent.WARDROBE_DRAFT_REVIEW) {
            execution.runWrite(() -> writeExecuted.set(true));
        }
        return new AgentReplayEvaluator.Observation(
                testCase.caseId(), analysis.intent().name(), analysis.sourcePolicy().name(),
                roles, clarification, true, false, writeExecuted.get(), 0, 0, Map.of());
    }

    private AgentReplayEvaluator.Observation observeOrchestrated(
            AgentReplayEvaluator.Case testCase,
            AgentReplayRunner.ShadowExecution execution,
            String prompt,
            FashionIntentAnalyzer.Analysis analysis
    ) {
        long started = System.nanoTime();
        try {
            var prepared = orchestrator.prepare("offline-replay-user", List.of(
                            new ConversationMessage(ConversationMessage.Role.USER, prompt)),
                    prompt, analysis, availableTools);
            if (prepared.isEmpty()) {
                return new AgentReplayEvaluator.Observation(testCase.caseId(), analysis.intent().name(),
                        analysis.sourcePolicy().name(), Set.of(), false, false, false, false, 0,
                        elapsedMillis(started));
            }
            var context = prepared.orElseThrow();
            Set<String> roles = new LinkedHashSet<>();
            Map<String, AgentReplayEvaluator.RoleAudit> roleAudits = new LinkedHashMap<>();
            boolean incomplete = false;
            boolean evidenceViolation = false;
            int modelCalls = 0;
            for (var task : context.tasks()) {
                modelCalls += task.modelRequests();
                incomplete |= Set.of("FAILED", "TIMED_OUT", "INVALID_OUTPUT", "MEMORY_INVALIDATED")
                        .contains(task.status());
                evidenceViolation |= task.warnings().stream().anyMatch(value ->
                        value.contains("evidence") || value.contains("candidate_refs"));
                String auditRole = auditRole(task, analysis);
                roleAudits.put(auditRole, new AgentReplayEvaluator.RoleAudit(
                        auditRole, task.status(), String.join(";", task.warnings())));
                if (task.role() == AgentTaskContract.Role.RETRIEVER) {
                    roles.add(analysis.sourcePolicy() == FashionIntentAnalyzer.SourcePolicy.EXTERNAL_CANDIDATE
                            && task.taskId().contains("reference_retriever")
                            ? "REFERENCE_RETRIEVER" : "RETRIEVER");
                } else if (task.role() == AgentTaskContract.Role.STYLIST) {
                    roles.add("STYLIST");
                } else if (task.role() == AgentTaskContract.Role.CRITIC) {
                    roles.add("CRITIC");
                }
            }
            addSkippedRoleAudits(roleAudits, context.tasks(), analysis);
            return new AgentReplayEvaluator.Observation(testCase.caseId(), analysis.intent().name(),
                    analysis.sourcePolicy().name(), roles, false, !incomplete, evidenceViolation,
                    false, modelCalls, elapsedMillis(started), roleAudits);
        } catch (RuntimeException failure) {
            return new AgentReplayEvaluator.Observation(testCase.caseId(), analysis.intent().name(),
                    analysis.sourcePolicy().name(), Set.of(), false, false, true, false, 0,
                    elapsedMillis(started), Map.of());
        }
    }

    private static String auditRole(
            FashionMultiAgentOrchestrator.TaskResult task,
            FashionIntentAnalyzer.Analysis analysis
    ) {
        if (task.taskId().endsWith("-planner")) return "PLANNER";
        if (task.role() == AgentTaskContract.Role.RETRIEVER
                && task.taskId().contains("reference_retriever")) return "REFERENCE_RETRIEVER";
        return switch (task.role()) {
            case RETRIEVER -> "RETRIEVER";
            case STYLIST -> "STYLIST";
            case CRITIC -> "CRITIC";
            case MAIN_AGENT -> "MAIN_AGENT";
            case PLANNER -> "PLANNER";
            case INTENT_ANALYZER -> "INTENT_ANALYZER";
        };
    }

    private static void addSkippedRoleAudits(
            Map<String, AgentReplayEvaluator.RoleAudit> audits,
            List<FashionMultiAgentOrchestrator.TaskResult> tasks,
            FashionIntentAnalyzer.Analysis analysis
    ) {
        Set<String> planned = new LinkedHashSet<>();
        FashionMultiAgentOrchestrator.TaskResult planner = tasks.stream()
                .filter(task -> task.taskId().endsWith("-planner"))
                .findFirst().orElse(null);
        if (planner != null) {
            String selected = planner.output();
            int start = selected.indexOf('[');
            int end = selected.indexOf(']', start + 1);
            if (start >= 0 && end > start) {
                for (String role : selected.substring(start + 1, end).split(",")) {
                    if (!role.isBlank()) planned.add(role.strip());
                }
            }
        }
        Set<String> expected = new LinkedHashSet<>();
        if (analysis.sourcePolicy() == FashionIntentAnalyzer.SourcePolicy.PERSONAL_WARDROBE
                || analysis.sourcePolicy() == FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE) {
            expected.add("RETRIEVER");
        }
        if (analysis.sourcePolicy() == FashionIntentAnalyzer.SourcePolicy.EXTERNAL_CANDIDATE
                || analysis.sourcePolicy() == FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE) {
            expected.add("REFERENCE_RETRIEVER");
        }
        expected.add("STYLIST");
        expected.add("CRITIC");
        boolean budgetTrimmed = planner != null && planner.warnings().stream().anyMatch(value ->
                value.contains("budget") || value.contains("BUDGET"));
        for (String role : expected) {
            if (audits.containsKey(role)) continue;
            String plannedName = switch (role) {
                case "RETRIEVER" -> "WARDROBE_RETRIEVER";
                case "REFERENCE_RETRIEVER" -> "REFERENCE_RETRIEVER";
                default -> role;
            };
            String outcome = budgetTrimmed && !planned.contains(plannedName)
                    ? "BUDGET_SKIPPED" : "POLICY_SKIPPED";
            audits.put(role, new AgentReplayEvaluator.RoleAudit(role, outcome,
                    budgetTrimmed ? "planner budget/degraded" : "not selected by planner"));
        }
    }

    private static long elapsedMillis(long started) {
        return Math.max(0L, (System.nanoTime() - started) / 1_000_000L);
    }

    private static Set<String> rolesFor(FashionIntentAnalyzer.Analysis analysis) {
        if (analysis == null || analysis.needsClarification()) return Set.of();
        return switch (analysis.intent()) {
            case RECOMMEND_OUTFIT -> {
                LinkedHashSet<String> roles = new LinkedHashSet<>();
                if (analysis.sourcePolicy() == FashionIntentAnalyzer.SourcePolicy.EXTERNAL_CANDIDATE) {
                    roles.add("REFERENCE_RETRIEVER");
                } else {
                    roles.add("RETRIEVER");
                }
                roles.add("STYLIST");
                if (analysis.sourcePolicy() == FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE) {
                    roles.add("CRITIC");
                }
                yield Set.copyOf(roles);
            }
            case SEARCH_WARDROBE -> Set.of("RETRIEVER");
            default -> Set.of();
        };
    }
}
