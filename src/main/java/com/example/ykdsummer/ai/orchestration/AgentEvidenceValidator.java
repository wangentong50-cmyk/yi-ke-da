package com.example.ykdsummer.ai.orchestration;

import java.util.List;

/** Backend validator for model-declared handoff references. */
public interface AgentEvidenceValidator {

    Validation validate(String userId, AgentTaskContract.Role role, List<String> candidateRefs,
                       List<String> evidenceIds);

    /** Namespace-aware validation hook; the legacy method remains source-compatible. */
    default Validation validate(String userId, AgentTaskContract.Role role, List<String> candidateRefs,
                                List<String> evidenceIds, String sourceNamespace) {
        return validate(userId, role, candidateRefs, evidenceIds);
    }

    static AgentEvidenceValidator noop() {
        return (userId, role, candidates, evidence) -> new Validation(
                candidates == null ? List.of() : List.copyOf(candidates),
                evidence == null ? List.of() : List.copyOf(evidence),
                List.of(), false);
    }

    record Validation(
            List<String> candidateRefs,
            List<String> evidenceIds,
            List<String> warnings,
            boolean authoritative
    ) {
        public Validation {
            candidateRefs = candidateRefs == null ? List.of() : List.copyOf(candidateRefs);
            evidenceIds = evidenceIds == null ? List.of() : List.copyOf(evidenceIds);
            warnings = warnings == null ? List.of() : List.copyOf(warnings);
        }
    }
}
