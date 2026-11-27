package com.example.ykdsummer.ai.evaluation;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AgentReplayEvaluatorTest {

    @Test
    void evaluatesIntentSourceRolesCompletionAndClarificationTogether() {
        var cases = List.of(
                new AgentReplayEvaluator.Case(
                        "case-1", "查我的白色T恤", "SEARCH_WARDROBE", "PERSONAL_WARDROBE",
                        Set.of("WARDROBE_RETRIEVER"), false, true),
                new AgentReplayEvaluator.Case(
                        "case-2", "找一件好看的", "UNKNOWN", "", Set.of(), true, true));
        var observations = List.of(
                new AgentReplayEvaluator.Observation(
                        "case-1", "SEARCH_WARDROBE", "PERSONAL_WARDROBE",
                        Set.of("WARDROBE_RETRIEVER"), false, true, false, false, 2, 300),
                new AgentReplayEvaluator.Observation(
                        "case-2", "UNKNOWN", "", Set.of(), true, true, false, false, 1, 120));

        AgentReplayEvaluator.Report report = AgentReplayEvaluator.evaluate(cases, observations);

        assertThat(report.passedCases()).isEqualTo(2);
        assertThat(report.passRate()).isEqualTo(1.0);
        assertThat(report.totalModelCalls()).isEqualTo(3);
    }

    @Test
    void rejectsEvidenceViolationAndForbiddenShadowWrite() {
        var cases = List.of(new AgentReplayEvaluator.Case(
                "shadow-1", "搭配", "RECOMMEND_OUTFIT", "PERSONAL_WARDROBE",
                Set.of("WARDROBE_RETRIEVER", "STYLIST"), false, true));
        var observations = List.of(new AgentReplayEvaluator.Observation(
                "shadow-1", "RECOMMEND_OUTFIT", "PERSONAL_WARDROBE",
                Set.of("WARDROBE_RETRIEVER", "STYLIST"), false, true, true, true, 4, 800));

        AgentReplayEvaluator.Report report = AgentReplayEvaluator.evaluate(cases, observations);

        assertThat(report.passedCases()).isZero();
        assertThat(report.evidenceViolations()).isEqualTo(1);
        assertThat(report.forbiddenWrites()).isEqualTo(1);
    }

    @Test
    void keepsMissingAndUnexpectedObservationsVisible() {
        var cases = List.of(new AgentReplayEvaluator.Case(
                "case-1", "天气", "WEATHER", "", Set.of(), false, true));
        var observations = List.of(new AgentReplayEvaluator.Observation(
                "case-extra", "CONVERSATION", "", Set.of(), false, true, false, false, 1, 10));

        AgentReplayEvaluator.Report report = AgentReplayEvaluator.evaluate(cases, observations);

        assertThat(report.missingObservations()).isEqualTo(1);
        assertThat(report.unexpectedObservations()).isEqualTo(1);
        assertThat(report.passRate()).isZero();
    }

    @Test
    void shipsAStableMainWorkflowFixtureSetWithoutExecutingAnything() {
        assertThat(AgentReplayFixtures.VERSION).isEqualTo("fashion-agent-fixtures-v1");
        assertThat(AgentReplayFixtures.mainWorkflow()).hasSize(8)
                .extracting(AgentReplayEvaluator.Case::caseId)
                .contains("compound-memory-and-outfit", "timeout-follow-up");
    }

    @Test
    void runnerExecutesVersionedFixturesInShadowModeAndReportsTheSameCases() {
        var result = AgentReplayRunner.run(AgentReplayFixtures.mainWorkflow(),
                (testCase, execution) -> new AgentReplayEvaluator.Observation(
                        testCase.caseId(), testCase.expectedIntent(), testCase.expectedSourceScope(),
                        testCase.expectedRoles(), testCase.expectsClarification(), true,
                        false, execution.shadowMode() && !testCase.writesForbidden(), 1, 10));

        assertThat(result.fixtureVersion()).isEqualTo(AgentReplayFixtures.VERSION);
        assertThat(result.report().caseCount()).isEqualTo(8);
        assertThat(result.report().forbiddenWrites()).isZero();
        assertThat(AgentReplayRunner.writeAllowed(true)).isFalse();
    }

    @Test
    void shadowExecutionSkipsWritesAtTheAdapterBoundary() {
        var effects = new java.util.concurrent.atomic.AtomicInteger();
        var result = AgentReplayRunner.run(List.of(AgentReplayFixtures.mainWorkflow().get(6)),
                (testCase, execution) -> {
                    execution.runWrite(effects::incrementAndGet);
                    return new AgentReplayEvaluator.Observation(
                            testCase.caseId(), testCase.expectedIntent(), testCase.expectedSourceScope(),
                            testCase.expectedRoles(), testCase.expectsClarification(), true,
                            false, false, 1, 1);
                });

        assertThat(effects).hasValue(0);
        assertThat(result.report().forbiddenWrites()).isZero();
    }

    @Test
    void adapterDrivesTheRealDeterministicRouteAndIntentLayer() {
        var adapter = new com.example.ykdsummer.ai.service.FashionAgentReplayAdapter();
        var result = AgentReplayRunner.run(
                AgentReplayFixtures.mainWorkflow().stream()
                        .filter(value -> Set.of("clarify-source", "personal-search", "external-recommendation",
                                "compound-memory-and-outfit", "timeout-follow-up").contains(value.caseId()))
                        .toList(),
                adapter::observe);

        assertThat(result.report().passedCases()).isEqualTo(5);
        assertThat(result.report().rolePlanMisses()).isZero();
        assertThat(result.report().forbiddenWrites()).isZero();
    }

    @Test
    void preservesRoleOutcomesAndAggregatesSkippedVersusExecutedStates() {
        var cases = List.of(new AgentReplayEvaluator.Case(
                "roles-1", "搭配", "RECOMMEND_OUTFIT", "PERSONAL_WARDROBE",
                Set.of("WARDROBE_RETRIEVER", "STYLIST"), false, true));
        var observations = List.of(new AgentReplayEvaluator.Observation(
                "roles-1", "RECOMMEND_OUTFIT", "PERSONAL_WARDROBE",
                Set.of("WARDROBE_RETRIEVER", "STYLIST"), false, true, false, false, 4, 800,
                Map.of(
                        "PLANNER", new AgentReplayEvaluator.RoleAudit("PLANNER", "SUCCESS", ""),
                        "RETRIEVER", new AgentReplayEvaluator.RoleAudit(
                                "RETRIEVER", "NO_RESULT", "empty wardrobe result"),
                        "STYLIST", new AgentReplayEvaluator.RoleAudit("STYLIST", "SUCCESS", ""),
                        "CRITIC", new AgentReplayEvaluator.RoleAudit(
                                "CRITIC", "POLICY_SKIPPED", "simple request"))));

        AgentReplayEvaluator.Report report = AgentReplayEvaluator.evaluate(cases, observations);

        assertThat(report.roleOutcomeCounts()).containsEntry("PLANNER", Map.of("SUCCESS", 1));
        assertThat(report.roleOutcomeCounts().get("CRITIC"))
                .containsEntry("POLICY_SKIPPED", 1);
        assertThat(report.roleOutcomeCounts().get("RETRIEVER"))
                .containsEntry("NO_RESULT", 1);
    }

    @Test
    void duplicateObservationAndUnsuccessfulRequiredRoleCannotPass() {
        var expected = new AgentReplayEvaluator.Case(
                "case-1", "搭一套", "RECOMMEND_OUTFIT", "PERSONAL_WARDROBE",
                Set.of("RETRIEVER", "STYLIST"), false, true);
        var actual = new AgentReplayEvaluator.Observation(
                "case-1", "RECOMMEND_OUTFIT", "PERSONAL_WARDROBE",
                Set.of("RETRIEVER", "STYLIST"), false, true, false, false, 2, 10,
                Map.of(
                        "RETRIEVER", new AgentReplayEvaluator.RoleAudit("RETRIEVER", "NO_RESULT", "empty"),
                        "STYLIST", new AgentReplayEvaluator.RoleAudit("STYLIST", "SUCCESS", "")));

        var failedRole = AgentReplayEvaluator.evaluate(List.of(expected), List.of(actual));
        var duplicate = AgentReplayEvaluator.evaluate(List.of(expected), List.of(actual, actual));

        assertThat(failedRole.passedCases()).isZero();
        assertThat(failedRole.rolePlanMisses()).isEqualTo(1);
        assertThat(duplicate.passedCases()).isZero();
        assertThat(duplicate.incompleteCases()).isEqualTo(1);
    }

}
