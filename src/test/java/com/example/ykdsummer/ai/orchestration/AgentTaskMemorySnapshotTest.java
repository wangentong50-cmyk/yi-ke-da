package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.ai.model.ConversationMessage;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AgentTaskMemorySnapshotTest {
    @Test
    void sharesOneBoundedImmutableViewAndMarksOmittedHistory() {
        List<ConversationMessage> history = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            history.add(new ConversationMessage(ConversationMessage.Role.USER, "消息" + i));
        }

        AgentTaskMemorySnapshot first = AgentTaskMemorySnapshot.from(history);
        AgentTaskMemorySnapshot second = AgentTaskMemorySnapshot.from(history);

        assertThat(first.snapshotId()).isEqualTo(second.snapshotId());
        assertThat(first.revision()).isEqualTo(second.revision());
        assertThat(first.recentMessages()).hasSize(20);
        assertThat(first.incomplete()).isTrue();
        assertThat(first.render()).startsWith("[历史快照有界截断；需要时查询原文]");
    }

    @Test
    void bindsSnapshotIdentityToTheAuthoritativeMemoryVersionWhenProvided() {
        List<ConversationMessage> history = List.of(
                new ConversationMessage(ConversationMessage.Role.USER, "白色T恤"));

        AgentTaskMemorySnapshot current = AgentTaskMemorySnapshot.from("alice", 4L, 9L, history);
        AgentTaskMemorySnapshot cleared = AgentTaskMemorySnapshot.from("alice", 5L, 1L, history);

        assertThat(current.userScope()).isEqualTo("alice");
        assertThat(current.memoryEpoch()).isEqualTo(4L);
        assertThat(current.summaryRevision()).isEqualTo(9L);
        assertThat(current.snapshotId()).isNotEqualTo(cleared.snapshotId());
    }
}
