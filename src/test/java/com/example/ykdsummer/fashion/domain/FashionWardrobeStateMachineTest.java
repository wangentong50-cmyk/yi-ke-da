package com.example.ykdsummer.fashion.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class FashionWardrobeStateMachineTest {
    @Test
    void allowsTheNormalCandidateAndTaskLifecycle() {
        assertThat(FashionWardrobeStateMachine.canCandidateTransition(
                ClothingCandidateStatus.PENDING_SELECTION, ClothingCandidateStatus.CUTOUT_SUBMITTED)).isTrue();
        assertThat(FashionWardrobeStateMachine.canCandidateTransition(
                ClothingCandidateStatus.CUTOUT_SUBMITTED, ClothingCandidateStatus.AWAITING_FINAL_CONFIRMATION)).isTrue();
        assertThat(FashionWardrobeStateMachine.canCandidateTransition(
                ClothingCandidateStatus.AWAITING_FINAL_CONFIRMATION, ClothingCandidateStatus.FINAL_CONFIRMED)).isTrue();
        assertThat(FashionWardrobeStateMachine.canTaskTransition(
                GarmentCutoutTaskStatus.PENDING, GarmentCutoutTaskStatus.PROCESSING)).isTrue();
        assertThat(FashionWardrobeStateMachine.canTaskTransition(
                GarmentCutoutTaskStatus.PROCESSING, GarmentCutoutTaskStatus.SUCCEEDED)).isTrue();
    }

    @Test
    void rejectsTerminalStateRewrites() {
        assertThatThrownBy(() -> FashionWardrobeStateMachine.requireCandidateTransition(
                ClothingCandidateStatus.FINAL_CONFIRMED, ClothingCandidateStatus.PENDING_SELECTION))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> FashionWardrobeStateMachine.requireTaskTransition(
                GarmentCutoutTaskStatus.SUCCEEDED, GarmentCutoutTaskStatus.PROCESSING))
                .isInstanceOf(IllegalStateException.class);
    }
}
