package com.example.ykdsummer.ai.memory;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ConversationInputIdentityTest {
    @Test void stablePlatformIdentityIsRestoredAndDoesNotLeakToNextRequest() {
        String stable;
        try (var first = ConversationInputIdentity.open("wx-123")) {
            stable = ConversationInputIdentity.turnKey();
            assertEquals(stable, ConversationInputIdentity.turnKey());
            try (var nested = ConversationInputIdentity.open("wx-456")) {
                assertNotEquals(stable, ConversationInputIdentity.turnKey());
            }
            assertEquals(stable, ConversationInputIdentity.turnKey());
        }
        assertNotEquals(stable, ConversationInputIdentity.turnKey());
    }
}
