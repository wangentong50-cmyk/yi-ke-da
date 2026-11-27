package com.example.ykdsummer.fashion.domain;

import java.time.Instant;

/** Durable receipt for one user's final confirmation of one wardrobe candidate. */
public record WardrobeConfirmationOperation(
        String operationId,
        long appUserId,
        String instanceId,
        String candidateId,
        int selectedVersion,
        long selectedAssetVersionId,
        long wardrobeItemId,
        String resultSummary,
        Instant createdAt,
        Instant completedAt
) {
    public WardrobeConfirmationOperation {
        operationId = required(operationId, "operationId");
        candidateId = required(candidateId, "candidateId");
        resultSummary = resultSummary == null ? "" : resultSummary.strip();
    }

    private static String required(String value, String field) {
        String cleaned = value == null ? "" : value.strip();
        if (cleaned.isBlank()) throw new IllegalArgumentException(field + " is required");
        return cleaned;
    }
}
