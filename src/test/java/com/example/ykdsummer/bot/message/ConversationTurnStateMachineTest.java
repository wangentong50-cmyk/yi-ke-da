package com.example.ykdsummer.bot.message;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ConversationTurnStateMachineTest {
    @Test
    void newerGenerationInterruptsAnActiveTurnAndRejectsStaleUpdates() {
        ConversationTurnStateMachine machine = new ConversationTurnStateMachine();
        machine.receive("user", 1);
        machine.move("user", 1, ConversationTurnStateMachine.State.QUEUED);
        machine.move("user", 1, ConversationTurnStateMachine.State.PLANNING);

        ConversationTurnStateMachine.Transition next = machine.receive("user", 2);

        assertThat(next.interruptedPrevious()).isTrue();
        assertThat(machine.move("user", 1, ConversationTurnStateMachine.State.RESPONDING)).isEmpty();
        assertThat(machine.current("user").orElseThrow().state())
                .isEqualTo(ConversationTurnStateMachine.State.RECEIVING_BATCH);
    }

    @Test
    void enforcesTheConversationLifecycle() {
        ConversationTurnStateMachine machine = new ConversationTurnStateMachine();
        machine.receive("user", 1);
        assertThatThrownBy(() -> machine.move(
                "user", 1, ConversationTurnStateMachine.State.COMPLETED))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void realToolAndAsyncWaitingPhasesAreLegalLifecycleStates() {
        ConversationTurnStateMachine machine = new ConversationTurnStateMachine();
        machine.receive("user", 1);
        machine.move("user", 1, ConversationTurnStateMachine.State.QUEUED);
        machine.move("user", 1, ConversationTurnStateMachine.State.PLANNING);
        machine.move("user", 1, ConversationTurnStateMachine.State.TOOL_EXECUTING);
        machine.move("user", 1, ConversationTurnStateMachine.State.WAITING_ASYNC_TASK);
        machine.move("user", 1, ConversationTurnStateMachine.State.TOOL_EXECUTING);
        machine.move("user", 1, ConversationTurnStateMachine.State.RESPONDING);

        assertThat(machine.current("user").orElseThrow().state())
                .isEqualTo(ConversationTurnStateMachine.State.RESPONDING);
    }

    @Test
    void terminalTurnsAreEvictedInsteadOfRetainingEveryHistoricalUser() {
        ConversationTurnStateMachine machine = new ConversationTurnStateMachine();
        machine.receive("user", 1);
        machine.move("user", 1, ConversationTurnStateMachine.State.QUEUED);
        machine.move("user", 1, ConversationTurnStateMachine.State.PLANNING);
        machine.move("user", 1, ConversationTurnStateMachine.State.RESPONDING);

        assertThat(machine.move("user", 1, ConversationTurnStateMachine.State.COMPLETED))
                .get().extracting(ConversationTurnStateMachine.Snapshot::state)
                .isEqualTo(ConversationTurnStateMachine.State.COMPLETED);
        assertThat(machine.current("user")).isEmpty();
    }
}
