package com.example.ykdsummer.ai.service;

import java.time.Instant;
import java.util.Optional;

/** Durable, short-lived metadata checkpoint for temporary garment references and choices. */
public interface TemporaryGarmentSessionPersistence {
    Optional<Snapshot> load(String userId, Instant now);

    void save(String userId, Snapshot snapshot);

    void delete(String userId);

    record Snapshot(
            String payloadJson,
            String sessionId,
            String state,
            String anchorReferenceId,
            String anchorAssetId,
            int anchorVersion,
            String candidateOrderJson,
            String selectedCandidateJson,
            Instant expiresAt
    ) {
        public Snapshot {
            payloadJson = payloadJson == null ? "{}" : payloadJson;
            sessionId = safe(sessionId);
            state = safe(state);
            anchorReferenceId = safe(anchorReferenceId);
            anchorAssetId = safe(anchorAssetId);
            anchorVersion = Math.max(0, anchorVersion);
            candidateOrderJson = candidateOrderJson == null ? "[]" : candidateOrderJson;
            selectedCandidateJson = selectedCandidateJson == null ? "null" : selectedCandidateJson;
        }

        private static String safe(String value) {
            return value == null ? "" : value.replace('\u0000', ' ').strip();
        }
    }
}
