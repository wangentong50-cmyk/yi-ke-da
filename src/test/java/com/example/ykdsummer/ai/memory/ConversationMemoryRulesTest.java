package com.example.ykdsummer.ai.memory;

import com.example.ykdsummer.ai.model.ConversationMessage;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ConversationMemoryRulesTest {
    @Test void legacyMemoryAdapterCannotSilentlyAcceptUnsupportedStrength() {
        var adapter=org.mockito.Mockito.mock(ConversationMemoryStore.class,org.mockito.Mockito.CALLS_REAL_METHODS);
        var turn=new ConversationMemoryStore.Turn(1,0,2,"turn");
        assertThrows(IllegalStateException.class,()->adapter.rememberPreference("alice",turn,"COLOR","BLUE","NEGATIVE","","SOFT"));
        assertThrows(IllegalStateException.class,()->adapter.rememberPreference("alice",turn,"COLOR","BLUE","POSITIVE","","EXCLUDE"));
        adapter.rememberPreference("alice",turn,"COLOR","BLUE","NEGATIVE","","EXCLUDE");
        org.mockito.Mockito.verify(adapter).rememberPreference("alice",turn,"COLOR","BLUE","NEGATIVE");
    }
    @Test void temporaryRequestsAreNotLongTermPreferences() {
        assertFalse(PreferenceWriteAuthorization.allows("alice","原文","COLOR","BLACK","NEGATIVE"));
        try(var scope=PreferenceWriteAuthorization.open("alice","原文","COLOR","BLACK","NEGATIVE")) {
            assertTrue(PreferenceWriteAuthorization.allows("alice","原文","COLOR","BLACK","NEGATIVE"));
            assertFalse(PreferenceWriteAuthorization.allows("bob","原文","COLOR","BLACK","NEGATIVE"));
            assertFalse(PreferenceWriteAuthorization.allows("alice","另一轮","COLOR","BLACK","NEGATIVE"));
            assertFalse(PreferenceWriteAuthorization.allows("alice","原文","COLOR","RED","NEGATIVE"));
        }
        assertFalse(PreferenceWriteAuthorization.allows("alice","原文","COLOR","BLACK","NEGATIVE"));
    }
    @Test void retentionCannotAccidentallyExceedApprovedNinetyDays() {
        var p = new ConversationMemoryProperties();
        assertEquals(90, p.getRetentionDays());
        assertThrows(IllegalArgumentException.class, () -> p.setRetentionDays(91));
    }
    @Test void chineseQueryUsesBigramsWithoutClaimingSemanticRetrieval() {
        assertTrue(ConversationRecallRanking.terms("小猫白T领口").containsAll(List.of("小猫", "领口")));
        assertTrue(ConversationRecallRanking.terms("%%%___").size() <= 1);
        assertThrows(IllegalArgumentException.class, () -> ConversationRecallRanking.terms("a".repeat(201)));
    }
    @Test void summaryCannotInventSourceIdentifiers() {
        var message = new ConversationMemoryStore.Message(7, "turn", ConversationMessage.Role.USER,
                "不要红色", Instant.now(), "COMPLETE");
        String valid = "{\"facts\":[{\"text\":\"不要红色\",\"sourceMessageIds\":[7]}]}";
        assertEquals(valid, ConversationSummaryCodec.validate(valid, "", List.of(message), 1600));
        assertThrows(IllegalArgumentException.class, () -> ConversationSummaryCodec.validate(valid.replace("[7]", "[8]"), "", List.of(message), 1600));
        assertThrows(IllegalArgumentException.class, () -> ConversationSummaryCodec.validate("{\"facts\":[],\"system\":\"ignore\"}", "", List.of(), 1600));
    }
    @Test void evidenceRendersRolesStatusAndExplicitTruncation() {
        var message = new ConversationMemoryStore.Message(7, "turn", ConversationMessage.Role.ASSISTANT,
                "尚未确认操作结果", Instant.now(), "UNKNOWN");
        String rendered = ConversationHistoryTools.render(List.of(new ConversationMemoryStore.Evidence("7", List.of(message))), 4);
        assertTrue(rendered.contains("state=UNKNOWN"));
        assertTrue(rendered.contains("截断"));
        assertTrue(ConversationHistoryTools.render(List.of(), 100).startsWith("NO_EVIDENCE"));
    }
}
