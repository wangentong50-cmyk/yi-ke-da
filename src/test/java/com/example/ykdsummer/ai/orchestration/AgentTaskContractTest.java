package com.example.ykdsummer.ai.orchestration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AgentTaskContractTest {
    private static final Instant DEADLINE = Instant.parse("2030-01-01T00:00:00Z");

    @Test
    void criticReceivesOnlyParentToolsAndReadOnlyCapabilities() {
        AgentTaskContract parent = AgentTaskContract.root(
                "task-1",
                Set.of("get_current_weather", "find_external_outfits", "generate_image"),
                Set.of("e-weather", "e-candidate"),
                8, 8, DEADLINE);

        AgentTaskContract critic = AgentTaskContract.child(
                parent, "task-1-critic", AgentTaskContract.Role.CRITIC,
                Set.of("get_current_weather", "find_external_outfits"),
                Set.of("e-weather", "e-candidate"),
                1, 1, DEADLINE);

        assertThat(critic.parentTaskId()).isEqualTo("task-1");
        assertThat(critic.depth()).isEqualTo(1);
        assertThat(critic.permitsTool("find_external_outfits")).isTrue();
        assertThat(critic.permitsTool("generate_image")).isFalse();
    }

    @Test
    void criticCannotReceiveWriteOrExternalTools() {
        AgentTaskContract parent = AgentTaskContract.root(
                "task-1", Set.of("generate_image"), Set.of(), 8, 8, DEADLINE);

        assertThatThrownBy(() -> AgentTaskContract.child(
                parent, "task-1-critic", AgentTaskContract.Role.CRITIC,
                Set.of("generate_image"), Set.of(), 1, 1, DEADLINE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot receive");

        AgentTaskContract recommendationParent = AgentTaskContract.root(
                "task-2", Set.of("recommend_outfits_from_wardrobe"), Set.of(), 8, 8, DEADLINE);
        assertThatThrownBy(() -> AgentTaskContract.child(
                recommendationParent, "task-2-critic", AgentTaskContract.Role.CRITIC,
                Set.of("recommend_outfits_from_wardrobe"), Set.of(), 1, 1, DEADLINE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot receive");

        assertThatThrownBy(() -> AgentTaskContract.child(
                recommendationParent, "task-2-main", AgentTaskContract.Role.MAIN_AGENT,
                Set.of(), Set.of(), 1, 1, DEADLINE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("MAIN_AGENT");
    }

    @Test
    void childCannotExpandParentToolsEvidenceBudgetOrRecursivelyDelegate() {
        AgentTaskContract parent = AgentTaskContract.root(
                "task-1", Set.of("get_current_weather"), Set.of("e1"), 4, 4, DEADLINE);

        assertThatThrownBy(() -> AgentTaskContract.child(
                parent, "child", AgentTaskContract.Role.RETRIEVER,
                Set.of("search_wardrobe"), Set.of("e1"), 1, 1, DEADLINE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exceed parent authority");
        assertThatThrownBy(() -> AgentTaskContract.child(
                parent, "child", AgentTaskContract.Role.RETRIEVER,
                Set.of("get_current_weather"), Set.of("e2"), 1, 1, DEADLINE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exceeds parent evidence");
        assertThatThrownBy(() -> AgentTaskContract.child(
                parent, "child", AgentTaskContract.Role.RETRIEVER,
                Set.of("get_current_weather"), Set.of("e1"), 5, 1, DEADLINE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exceeds parent budget");

        AgentTaskContract child = AgentTaskContract.child(
                parent, "child", AgentTaskContract.Role.RETRIEVER,
                Set.of("get_current_weather"), Set.of("e1"), 1, 1, DEADLINE);
        assertThatThrownBy(() -> AgentTaskContract.child(
                child, "grandchild", AgentTaskContract.Role.RETRIEVER,
                Set.of("get_current_weather"), Set.of("e1"), 1, 1, DEADLINE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("nested child");

        assertThatThrownBy(() -> AgentTaskContract.child(
                parent, "late-child", AgentTaskContract.Role.RETRIEVER,
                Set.of("get_current_weather"), Set.of("e1"), 1, 1,
                DEADLINE.plusSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("deadline");

        AgentTaskContract readOnly = AgentTaskContract.child(
                parent, "read-only", AgentTaskContract.Role.CRITIC,
                Set.of(), Set.of(), 1, 0, DEADLINE);
        assertThat(readOnly.maxToolRounds()).isZero();
    }
}
