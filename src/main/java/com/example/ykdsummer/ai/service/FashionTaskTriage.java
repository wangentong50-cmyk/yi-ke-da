package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.AgentToolCatalog;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Schedules an already planned workflow.
 *
 * <p>This class deliberately does not inspect the user's wording. Semantic
 * interpretation belongs to the RoutePlan; this layer only estimates work
 * from validated plan structure and catalog metadata.</p>
 */
final class FashionTaskTriage {

    enum TaskClass { SIMPLE, CLARIFY, COMPLEX, ASYNC }

    record Result(TaskClass taskClass, int complexityScore, List<String> reasons) {
        Result {
            if (taskClass == null) throw new IllegalArgumentException("taskClass is required");
            complexityScore = Math.max(0, complexityScore);
            reasons = reasons == null ? List.of() : List.copyOf(reasons);
        }

        boolean needsMultiAgentPlanning() {
            return taskClass == TaskClass.COMPLEX;
        }
    }

    private FashionTaskTriage() { }

    static Result classify(FashionIntentAnalyzer.Analysis analysis, LlmToolRoutePlanner.Plan plan) {
        if (analysis == null || plan == null) {
            return new Result(TaskClass.CLARIFY, 0, List.of("missing_route_plan"));
        }
        if (analysis.needsClarification() || plan.decision() == LlmToolRoutePlanner.Decision.CLARIFY) {
            return new Result(TaskClass.CLARIFY, 0, List.of("llm_clarification"));
        }

        Set<String> tools = new LinkedHashSet<>(plan.selectedTools());
        List<String> reasons = new ArrayList<>();
        int score = 0;
        if (plan.generateImage()
                || tools.stream().map(AgentToolCatalog::find).flatMap(java.util.Optional::stream)
                .anyMatch(definition -> definition.executionMode() == AgentToolCatalog.ExecutionMode.ASYNC_TASK)) {
            reasons.add("long_running_media_workflow");
            return new Result(TaskClass.ASYNC, Math.max(1, plan.steps().size()), reasons);
        }
        if (analysis.intent() == FashionIntentAnalyzer.Intent.REVIEW) {
            reasons.add("structured_review");
            reasons.add("critic_required");
            return new Result(TaskClass.COMPLEX, Math.max(3, plan.steps().size()), reasons);
        }
        if (plan.steps().size() > 1) {
            score += plan.steps().size() - 1;
            reasons.add("multi_step_dependency");
        }
        if (plan.capabilityPackages().size() > 1) {
            score += plan.capabilityPackages().size();
            reasons.add("multiple_capability_packages");
        }
        if (analysis.sourcePolicy() == FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE) {
            score += 3;
            reasons.add("cross_source_dependency");
        }
        if (plan.constraints().hard().size() + plan.constraints().soft().size() >= 3) {
            score += 2;
            reasons.add("multiple_structured_constraints");
        }
        if (score >= 2) return new Result(TaskClass.COMPLEX, score, reasons);
        reasons.add("single_planned_workflow");
        return new Result(TaskClass.SIMPLE, score, reasons);
    }
}
