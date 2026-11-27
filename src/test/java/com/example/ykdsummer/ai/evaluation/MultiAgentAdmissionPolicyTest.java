package com.example.ykdsummer.ai.evaluation;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.evaluation.MultiAgentAdmissionPolicy.Reason;
import com.example.ykdsummer.ai.evaluation.MultiAgentAdmissionPolicy.Snapshot;
import org.junit.jupiter.api.Test;

class MultiAgentAdmissionPolicyTest {

    @Test
    void rejectsWhenNoComparableCandidateExists() {
        assertThat(MultiAgentAdmissionPolicy.assess(baseline(), null).reason())
                .isEqualTo(Reason.MISSING_MULTI_AGENT_CANDIDATE);
    }

    @Test
    void admitsOnlyAQualityImprovementWithinEvidenceLatencyAndCallBudgets() {
        var decision = MultiAgentAdmissionPolicy.assess(
                baseline(), snapshot(80, 0.90, 0.0, 1500, 2.4));

        assertThat(decision.admitted()).isTrue();
        assertThat(decision.reason()).isEqualTo(Reason.ADMITTED);
        assertThat(decision.taskSuccessGain()).isCloseTo(0.05, within(0.000001));
    }

    @Test
    void rejectsEvidenceViolationsBeforeTradingThemForQuality() {
        var decision = MultiAgentAdmissionPolicy.assess(
                baseline(), snapshot(80, 0.95, 0.01, 1200, 2.0));

        assertThat(decision.reason()).isEqualTo(Reason.EVIDENCE_VIOLATION);
    }

    @Test
    void rejectsAnImprovementSmallerThanFivePercentagePoints() {
        var decision = MultiAgentAdmissionPolicy.assess(
                baseline(), snapshot(80, 0.899, 0.0, 1200, 2.0));

        assertThat(decision.reason()).isEqualTo(Reason.QUALITY_GAIN_TOO_SMALL);
    }

    @Test
    void rejectsLatencyAndModelCallBudgetRegressions() {
        assertThat(MultiAgentAdmissionPolicy.assess(
                baseline(), snapshot(80, 0.90, 0.0, 2100, 2.0)).reason())
                .isEqualTo(Reason.LATENCY_BUDGET_EXCEEDED);
        assertThat(MultiAgentAdmissionPolicy.assess(
                baseline(), snapshot(80, 0.90, 0.0, 1500, 2.6)).reason())
                .isEqualTo(Reason.MODEL_CALL_BUDGET_EXCEEDED);
    }

    @Test
    void requiresEnoughPairedSamples() {
        assertThat(MultiAgentAdmissionPolicy.assess(
                baseline(), snapshot(29, 0.95, 0.0, 1200, 2.0)).reason())
                .isEqualTo(Reason.INSUFFICIENT_SAMPLE);
    }

    private static Snapshot baseline() {
        return snapshot(80, 0.85, 0.0, 1000, 1.0);
    }
    private static MultiAgentAdmissionPolicy.ReleaseEvidence release(double simplerQuality,double lower,int unnecessary) {
        var modes=java.util.Map.of("DIRECT",baseline(),"DETERMINISTIC_CHILDREN",baseline(),
            "SINGLE_LLM",snapshot(80,simplerQuality,0,1000,1),"LLM_CHILDREN",snapshot(80,.95,0,1200,2));
        return new MultiAgentAdmissionPolicy.ReleaseEvidence(modes,"SINGLE_LLM",MultiAgentAdmissionPolicy.policyVersion(),true,
            80,java.util.Map.of("DIRECT",lower,"SINGLE_LLM",lower),12,0,unnecessary);
    }
    @Test void releaseRequiresGainOverFrozenSimplerBaseline() {
        assertThat(MultiAgentAdmissionPolicy.assessRelease(release(.95,.01,0)).reason()).isEqualTo(Reason.QUALITY_GAIN_TOO_SMALL);
        assertThat(MultiAgentAdmissionPolicy.assessRelease(release(.85,.01,0)).admitted()).isTrue();
    }
    @Test void releaseBlocksUncertainGainAndExtraCallsOnSimpleTasks() {
        assertThat(MultiAgentAdmissionPolicy.assessRelease(release(.85,0,0)).reason()).isEqualTo(Reason.UNCERTAIN_QUALITY_GAIN);
        assertThat(MultiAgentAdmissionPolicy.assessRelease(release(.85,.01,1)).reason()).isEqualTo(Reason.TRIGGER_CONTRACT_VIOLATION);
    }
    @Test void legacyTwoModeReportCannotPassReleaseGate() {
        var legacy=new MultiAgentAdmissionPolicy.ReleaseEvidence(java.util.Map.of("DIRECT",baseline(),"LLM_CHILDREN",baseline()),
            "DIRECT",MultiAgentAdmissionPolicy.policyVersion(),true,80,java.util.Map.of("DIRECT",.01),12,0,0);
        assertThat(MultiAgentAdmissionPolicy.assessRelease(legacy).reason()).isEqualTo(Reason.MISSING_FOUR_ARM_EVIDENCE);
    }
    private static Snapshot snapshot(int n,double quality,double violations,double p95,double calls){
        return new Snapshot(n,quality,violations,p95,calls,1000,0.01,"fixture-only",true,"same-fixture-dataset");
    }
    @Test void missingHumanOrPricedEvidenceCannotAdmitRollout(){
        assertThat(MultiAgentAdmissionPolicy.assess(baseline(),new Snapshot(80,.95,0,1000,2)).reason()).isEqualTo(Reason.MISSING_HUMAN_REVIEW);
        assertThat(MultiAgentAdmissionPolicy.assess(baseline(),new Snapshot(80,.95,0,1000,2,0,0,"",true,"same-fixture-dataset")).reason()).isEqualTo(Reason.MISSING_COST_EVIDENCE);
        assertThat(MultiAgentAdmissionPolicy.assess(baseline(),new Snapshot(80,.95,0,1000,2,3000,.01,"fixture-only",true,"same-fixture-dataset")).reason()).isEqualTo(Reason.TOKEN_BUDGET_EXCEEDED);
        assertThat(MultiAgentAdmissionPolicy.assess(baseline(),new Snapshot(80,.95,0,1000,2,1000,.03,"fixture-only",true,"same-fixture-dataset")).reason()).isEqualTo(Reason.COST_BUDGET_EXCEEDED);
    }

    private static org.assertj.core.data.Offset<Double> within(double value) {
        return org.assertj.core.data.Offset.offset(value);
    }
}
