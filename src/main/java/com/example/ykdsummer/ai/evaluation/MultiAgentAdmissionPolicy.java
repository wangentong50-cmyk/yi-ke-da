package com.example.ykdsummer.ai.evaluation;

/**
 * Objective admission gate for an optional multi-Agent candidate.
 *
 * <p>This class does not enable a runtime feature. It prevents a Stylist/Critic pipeline from being
 * enabled merely because it looks architecturally sophisticated. Both snapshots must come from the
 * same end-to-end dataset and environment.</p>
 */
public final class MultiAgentAdmissionPolicy {
    private static final com.fasterxml.jackson.databind.JsonNode POLICY=loadPolicy();
    public static final int MINIMUM_SAMPLE_SIZE = POLICY.path("minimumPairedCases").asInt();
    public static final double MINIMUM_TASK_SUCCESS_GAIN = POLICY.path("minimumAcceptanceGain").asDouble();
    public static final double MAXIMUM_LATENCY_RATIO = POLICY.path("maximumLatencyRatio").asDouble();
    public static final double MAXIMUM_MODEL_CALL_RATIO = POLICY.path("maximumModelCallRatio").asDouble();
    public static String policyVersion(){return POLICY.path("version").asText();}
    private static com.fasterxml.jackson.databind.JsonNode loadPolicy(){
        try(var in=MultiAgentAdmissionPolicy.class.getResourceAsStream("/agent-expert-admission-policy.json")){
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(java.util.Objects.requireNonNull(in));
        }catch(Exception invalid){throw new ExceptionInInitializerError(invalid);}
    }

    public enum Reason {
        ADMITTED,
        MISSING_SINGLE_AGENT_BASELINE,
        MISSING_MULTI_AGENT_CANDIDATE,
        INSUFFICIENT_SAMPLE,
        EVIDENCE_VIOLATION,
        QUALITY_GAIN_TOO_SMALL,
        LATENCY_BUDGET_EXCEEDED,
        MODEL_CALL_BUDGET_EXCEEDED,
        MISSING_HUMAN_REVIEW,
        UNEQUAL_INPUT,
        MISSING_COST_EVIDENCE,
        TOKEN_BUDGET_EXCEEDED,
        COST_BUDGET_EXCEEDED,
        MISSING_FOUR_ARM_EVIDENCE,
        UNFROZEN_BASELINE,
        UNCERTAIN_QUALITY_GAIN,
        TRIGGER_CONTRACT_VIOLATION,
        POLICY_VERSION_MISMATCH
    }

    public record Snapshot(
            int sampleSize,
            double taskSuccessRate,
            double evidenceViolationRate,
            double latencyP95Ms,
            double averageModelCalls,
            double averageTokens,
            double averageCost,
            String currency,
            boolean humanReviewed,
            String datasetHash
    ) {
        /** Legacy summaries lack paired human/cost evidence and cannot admit a rollout. */
        public Snapshot(int n,double success,double violations,double p95,double calls){
            this(n,success,violations,p95,calls,Double.NaN,Double.NaN,"",false,"");
        }
        public Snapshot {
            if (sampleSize < 0) throw new IllegalArgumentException("sampleSize must not be negative");
            requireRate("taskSuccessRate", taskSuccessRate);
            requireRate("evidenceViolationRate", evidenceViolationRate);
            if (!Double.isFinite(latencyP95Ms) || latencyP95Ms <= 0) {
                throw new IllegalArgumentException("latencyP95Ms must be positive and finite");
            }
            if (!Double.isFinite(averageModelCalls) || averageModelCalls <= 0) {
                throw new IllegalArgumentException("averageModelCalls must be positive and finite");
            }
        }
    }

    public record Decision(
            boolean admitted,
            Reason reason,
            double taskSuccessGain,
            double latencyRatio,
            double modelCallRatio
    ) { }

    private MultiAgentAdmissionPolicy() { }

    /** Release callers must use this contract; two-arm assess is only a stage diagnostic. */
    public record ReleaseEvidence(java.util.Map<String, Snapshot> modes,String frozenSimplifiedBaseline,
            String policyVersion,boolean frozenBeforeHoldout,int independentGroups,
            java.util.Map<String, Double> pairedGainLowerBounds,int triggerCases,double triggerErrorRate,
            int unnecessaryExpertCalls) {
        public ReleaseEvidence {
            modes=java.util.Map.copyOf(modes); pairedGainLowerBounds=java.util.Map.copyOf(pairedGainLowerBounds);
        }
    }
    public static Decision assessRelease(ReleaseEvidence evidence) {
        if(evidence==null)return rejected(Reason.MISSING_FOUR_ARM_EVIDENCE);
        if(!policyVersion().equals(evidence.policyVersion()))return rejected(Reason.POLICY_VERSION_MISMATCH);
        var required=new java.util.HashSet<String>(); POLICY.path("requiredModes").forEach(v->required.add(v.asText()));
        if(!evidence.modes().keySet().equals(required))return rejected(Reason.MISSING_FOUR_ARM_EVIDENCE);
        if(!evidence.frozenBeforeHoldout() || !required.contains(evidence.frozenSimplifiedBaseline())
                || "LLM_CHILDREN".equals(evidence.frozenSimplifiedBaseline()))return rejected(Reason.UNFROZEN_BASELINE);
        if(evidence.independentGroups()<POLICY.path("minimumIndependentGroups").asInt())return rejected(Reason.INSUFFICIENT_SAMPLE);
        if(evidence.triggerCases()<POLICY.path("minimumTriggerCases").asInt()
                || !Double.isFinite(evidence.triggerErrorRate()) || evidence.triggerErrorRate()<0
                || evidence.triggerErrorRate()>POLICY.path("maximumTriggerErrorRate").asDouble()
                || evidence.unnecessaryExpertCalls()!=0)return rejected(Reason.TRIGGER_CONTRACT_VIOLATION);
        var multi=evidence.modes().get("LLM_CHILDREN"); var direct=evidence.modes().get("DIRECT");
        // Even non-selected arms must have valid, paired, reviewed usage evidence.
        for(var other:evidence.modes().values()) {
            if(other.sampleSize()!=multi.sampleSize() || !other.humanReviewed()
                || !java.util.Objects.equals(other.datasetHash(),multi.datasetHash()) || other.evidenceViolationRate()!=0
                || !positive(other.averageCost()) || !positive(other.averageTokens())
                || !java.util.Objects.equals(other.currency(),multi.currency()))return rejected(Reason.EVIDENCE_VIOLATION);
        }
        for(String baseline:java.util.Set.of("DIRECT")) {
            var decision=assess(evidence.modes().get(baseline),multi); if(!decision.admitted())return decision;
        }
        var simplified=assess(evidence.modes().get(evidence.frozenSimplifiedBaseline()),multi);
        if(!simplified.admitted())return simplified;
        for(String baseline:new java.util.HashSet<>(java.util.List.of("DIRECT",evidence.frozenSimplifiedBaseline()))) {
            var lower=evidence.pairedGainLowerBounds().get(baseline);
            if(lower==null || !Double.isFinite(lower) || lower<=0 || lower>1)return rejected(Reason.UNCERTAIN_QUALITY_GAIN);
        }
        return assess(direct,multi);
    }

    public static Decision assess(Snapshot singleAgent, Snapshot multiAgent) {
        if (singleAgent == null) return rejected(Reason.MISSING_SINGLE_AGENT_BASELINE);
        if (multiAgent == null) return rejected(Reason.MISSING_MULTI_AGENT_CANDIDATE);

        double gain = multiAgent.taskSuccessRate() - singleAgent.taskSuccessRate();
        double latencyRatio = multiAgent.latencyP95Ms() / singleAgent.latencyP95Ms();
        double modelCallRatio = multiAgent.averageModelCalls() / singleAgent.averageModelCalls();
        if (singleAgent.sampleSize() < MINIMUM_SAMPLE_SIZE || multiAgent.sampleSize() < MINIMUM_SAMPLE_SIZE) {
            return rejected(Reason.INSUFFICIENT_SAMPLE, gain, latencyRatio, modelCallRatio);
        }
        if(!singleAgent.humanReviewed()||!multiAgent.humanReviewed())return rejected(Reason.MISSING_HUMAN_REVIEW,gain,latencyRatio,modelCallRatio);
        if(singleAgent.datasetHash()==null||singleAgent.datasetHash().isBlank()||!singleAgent.datasetHash().equals(multiAgent.datasetHash()))
            return rejected(Reason.UNEQUAL_INPUT,gain,latencyRatio,modelCallRatio);
        if (multiAgent.evidenceViolationRate() > 0.0 || singleAgent.evidenceViolationRate()>0.0) {
            return rejected(Reason.EVIDENCE_VIOLATION, gain, latencyRatio, modelCallRatio);
        }
        if (gain + 1.0e-9 < MINIMUM_TASK_SUCCESS_GAIN) {
            return rejected(Reason.QUALITY_GAIN_TOO_SMALL, gain, latencyRatio, modelCallRatio);
        }
        if (latencyRatio > MAXIMUM_LATENCY_RATIO || multiAgent.latencyP95Ms()>POLICY.path("maximumLatencyP95Ms").asDouble()) {
            return rejected(Reason.LATENCY_BUDGET_EXCEEDED, gain, latencyRatio, modelCallRatio);
        }
        if (modelCallRatio > MAXIMUM_MODEL_CALL_RATIO) {
            return rejected(Reason.MODEL_CALL_BUDGET_EXCEEDED, gain, latencyRatio, modelCallRatio);
        }
        if(!positive(singleAgent.averageTokens())||!positive(multiAgent.averageTokens())
                ||!positive(singleAgent.averageCost())||!positive(multiAgent.averageCost())
                ||singleAgent.currency()==null||singleAgent.currency().isBlank()||!singleAgent.currency().equals(multiAgent.currency()))
            return rejected(Reason.MISSING_COST_EVIDENCE,gain,latencyRatio,modelCallRatio);
        if(multiAgent.averageTokens()/singleAgent.averageTokens()>POLICY.path("maximumTokenRatio").asDouble())
            return rejected(Reason.TOKEN_BUDGET_EXCEEDED,gain,latencyRatio,modelCallRatio);
        if(multiAgent.averageCost()/singleAgent.averageCost()>POLICY.path("maximumCostRatio").asDouble())
            return rejected(Reason.COST_BUDGET_EXCEEDED,gain,latencyRatio,modelCallRatio);
        return new Decision(true, Reason.ADMITTED, gain, latencyRatio, modelCallRatio);
    }

    private static Decision rejected(Reason reason) {
        return rejected(reason, Double.NaN, Double.NaN, Double.NaN);
    }

    private static Decision rejected(Reason reason, double gain, double latencyRatio, double modelCallRatio) {
        return new Decision(false, reason, gain, latencyRatio, modelCallRatio);
    }

    private static void requireRate(String name, double value) {
        if (!Double.isFinite(value) || value < 0 || value > 1) {
            throw new IllegalArgumentException(name + " must be between 0 and 1");
        }
    }
    private static boolean positive(double value){return Double.isFinite(value)&&value>0;}
}
