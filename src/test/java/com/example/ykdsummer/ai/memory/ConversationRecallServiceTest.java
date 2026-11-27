package com.example.ykdsummer.ai.memory;

import com.example.ykdsummer.ai.model.ConversationMessage;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ConversationRecallServiceTest {
    private final ConversationMemoryStore store = mock(ConversationMemoryStore.class);
    private static ConversationMemoryStore.Evidence evidence(long id) {
        return new ConversationMemoryStore.Evidence(Long.toString(id), List.of(new ConversationMemoryStore.Message(id, "t" + id,
                ConversationMessage.Role.USER, "小猫白T领口太紧", Instant.now(), "COMPLETE")));
    }
    @Test void hybridRecallRereadsSourcesAndRejectsStaleOrForeignVectorHits() {
        when(store.search("alice", "小猫白T", 20)).thenReturn(List.of(evidence(1)));
        when(store.read("alice", "1")).thenReturn(Optional.of(evidence(1)));
        when(store.read("alice", "2")).thenReturn(Optional.of(evidence(2)));
        when(store.read("alice", "999")).thenReturn(Optional.empty());
        var service = new ConversationRecallService(store, (user, query, limit) -> List.of("999", "2", "1"));
        var result = service.search("alice", "小猫白T", 3);
        assertEquals(List.of("1", "2"), result.stream().map(ConversationMemoryStore.Evidence::evidenceId).toList());
        verify(store).read("alice", "999");
    }
    @Test void vectorFailureFallsBackToLexicalSources() {
        when(store.search(anyString(), anyString(), anyInt())).thenReturn(List.of(evidence(1)));
        when(store.read("alice", "1")).thenReturn(Optional.of(evidence(1)));
        var service = new ConversationRecallService(store, (user, query, limit) -> { throw new IllegalStateException("vector down"); });
        assertEquals(1, service.search("alice", "小猫", 3).size());
    }
    @Test void databaseFailureDoesNotMasqueradeAsAnEmptyRecall() {
        when(store.search(anyString(), anyString(), anyInt())).thenThrow(new IllegalStateException("db down"));
        var service = new ConversationRecallService(store, (u, q, n) -> List.of());
        assertThrows(IllegalStateException.class, () -> service.search("alice", "小猫", 3));
    }
    @Test void ownerKeysSeparateManagedInstancesAndRejectUnknownIdentity() {
        assertNotEquals(ConversationVectorMemory.ownerKey("managed:a:alice"), ConversationVectorMemory.ownerKey("managed:b:alice"));
        assertThrows(IllegalArgumentException.class, () -> ConversationVectorMemory.ownerKey("anonymous"));
    }
}
