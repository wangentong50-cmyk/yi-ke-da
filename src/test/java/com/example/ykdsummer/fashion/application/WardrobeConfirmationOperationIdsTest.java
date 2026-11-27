package com.example.ykdsummer.fashion.application;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WardrobeConfirmationOperationIdsTest {

    @Test
    void keepsTheSameBusinessIdentityAcrossRetries() {
        String first = WardrobeConfirmationOperationIds.forCandidate("wechat-user", "candidate-a");
        String retry = WardrobeConfirmationOperationIds.forCandidate("wechat-user", "candidate-a");

        assertThat(first).hasSize(64).isEqualTo(retry);
    }

    @Test
    void separatesUsersAndCandidates() {
        String userA = WardrobeConfirmationOperationIds.forCandidate("wechat-user-a", "candidate-a");
        String userB = WardrobeConfirmationOperationIds.forCandidate("wechat-user-b", "candidate-a");
        String candidateB = WardrobeConfirmationOperationIds.forCandidate("wechat-user-a", "candidate-b");

        assertThat(userA).isNotEqualTo(userB).isNotEqualTo(candidateB);
    }

    @Test
    void confirmationAttemptsCarryOneRequestBindingAcrossTheSameTurn() {
        try (WardrobeConfirmationRequest ignored = WardrobeConfirmationRequest.open("wechat-user")) {
            WardrobeConfirmationRequest.record("wechat-user", "candidate-a", 2);
            WardrobeConfirmationRequest.Attempt attempt =
                    WardrobeConfirmationRequest.attempts("wechat-user").getFirst();

            assertThat(attempt.requestId()).isNotBlank();
            assertThat(attempt.operationId())
                    .isEqualTo(WardrobeConfirmationOperationIds.forCandidate("wechat-user", "candidate-a"));
        }
    }
}
