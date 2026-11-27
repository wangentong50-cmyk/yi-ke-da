package com.example.ykdsummer.ai.memory;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.fashion.application.FashionDecisionEvidenceStore;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;

class ParentPreferenceToolsTest {
    private static final String INPUT="以后不要给我推荐黑色的上衣了";
    private final ConversationMemoryStore store=mock(ConversationMemoryStore.class);
    private final ConversationContextService context=new ConversationContextService(store,new ConversationMemoryProperties(),
            (user,snapshot,prompt)->Optional.empty());
    private final LlmToolRoutePlanner verifier=mock(LlmToolRoutePlanner.class);
    private final FashionDecisionEvidenceStore decisions=mock(FashionDecisionEvidenceStore.class);
    private final ConversationHistoryTools tools=new ConversationHistoryTools(store,context,mock(ObjectProvider.class));
    private final ConversationMemoryStore.Turn turn=new ConversationMemoryStore.Turn(1,0,1,"current");

    private void open(String category) {
        when(store.begin(eq("alice"),anyString(),eq(INPUT))).thenReturn(turn);
        when(verifier.verifiesLongTermPreference(INPUT,"COLOR","BLACK","NEGATIVE",category,"EXCLUDE")).thenReturn(true);
        tools.setPreferenceVerifier(verifier);
        tools.setDecisions(decisions);
        context.open("alice",INPUT);
    }

    @ParameterizedTest @ValueSource(strings={"TOP","BOTTOM","OUTERWEAR","ONE_PIECE","T_SHIRT"})
    void verifiedParentOrSubtypeWritesWithTheExactAuthorizedSource(String category) {
        try(var session=AgentSessionContext.open(new AgentSessionContext.Snapshot("alice","session",INPUT))) {
            open(category);
            doAnswer(call->{assertThat(PreferenceWriteAuthorization.allows("alice",INPUT,"COLOR","BLACK","NEGATIVE",category)).isTrue();return null;})
                .when(store).rememberPreference("alice",turn,"COLOR","BLACK","NEGATIVE",category,"EXCLUDE");
            assertThat(tools.remember("COLOR","BLACK","NEGATIVE",category,"EXCLUDE")).startsWith("SAVED：");
            assertThat(context.authoritativeReply("alice","模型想追问")).startsWith("已保存");
            verify(store).rememberPreference("alice",turn,"COLOR","BLACK","NEGATIVE",category,"EXCLUDE");
            verify(decisions).record(eq("PREFERENCE_WRITE"),argThat(value->value.toString().contains("code=COMMITTED")),eq(0L),eq(1));
        } finally {context.close();}
    }

    @Test void invalidScopeIsAParameterFailureAndNeverAsksTheUserToClarifyAgain() {
        try(var session=AgentSessionContext.open(new AgentSessionContext.Snapshot("alice","session",INPUT))) {
            open("NOT_A_CATEGORY");
            assertThat(tools.remember("COLOR","BLACK","NEGATIVE","NOT_A_CATEGORY","EXCLUDE")).contains("INVALID_PARAMETERS");
            assertThat(context.authoritativeReply("alice","我记住了")).contains("参数校验失败","未保存").doesNotContain("请明确","请先澄清");
            assertThat(context.confirmedReply("alice")).isNull();
            verifyNoInteractions(verifier);
            verify(store,never()).rememberPreference(anyString(),any(),anyString(),anyString(),anyString(),anyString(),anyString());
        } finally {context.close();}
    }

    @ParameterizedTest @EnumSource(PreferenceWriteRejectedException.Reason.class)
    void sourceAndEpochFailuresRetainTheirOwnCodes(PreferenceWriteRejectedException.Reason reason) {
        try(var session=AgentSessionContext.open(new AgentSessionContext.Snapshot("alice","session",INPUT))) {
            open("TOP");
            doThrow(new PreferenceWriteRejectedException(reason)).when(store)
                .rememberPreference("alice",turn,"COLOR","BLACK","NEGATIVE","TOP","EXCLUDE");
            assertThat(tools.remember("COLOR","BLACK","NEGATIVE","TOP","EXCLUDE")).contains(reason.name());
            assertThat(context.authoritativeReply("alice","已保存")).contains("未保存").doesNotStartWith("已保存");
            assertThat(context.confirmedReply("alice")).isNull();
        } finally {context.close();}
    }

    @Test void temporaryOrUnverifiedTextCannotWriteEvenWithValidParentParameters() {
        try(var session=AgentSessionContext.open(new AgentSessionContext.Snapshot("alice","session",INPUT))) {
            open("TOP");
            when(verifier.verifiesLongTermPreference(INPUT,"COLOR","BLACK","NEGATIVE","TOP","EXCLUDE")).thenReturn(false);
            assertThat(tools.remember("COLOR","BLACK","NEGATIVE","TOP","EXCLUDE")).contains("VERIFICATION_REQUIRED");
            assertThat(context.authoritativeReply("alice","已保存")).contains("尚未核实","暂未保存");
            verify(store,never()).rememberPreference(anyString(),any(),anyString(),anyString(),anyString(),anyString(),anyString());
        } finally {context.close();}
    }

    @Test void storageFailureIsNotReportedAsUnclearIntentAndASuccessfulRetryWins() {
        try(var session=AgentSessionContext.open(new AgentSessionContext.Snapshot("alice","session",INPUT))) {
            open("TOP");
            doThrow(new org.springframework.dao.DataAccessResourceFailureException("secret database detail")).doNothing()
                .when(store).rememberPreference("alice",turn,"COLOR","BLACK","NEGATIVE","TOP","EXCLUDE");
            assertThat(tools.remember("COLOR","BLACK","NEGATIVE","TOP","EXCLUDE")).contains("STORAGE_UNAVAILABLE").doesNotContain("secret");
            assertThat(context.authoritativeReply("alice","已保存")).contains("无法确认").doesNotContain("请明确","secret");
            assertThat(tools.remember("COLOR","BLACK","NEGATIVE","TOP","EXCLUDE")).startsWith("SAVED：");
            assertThat(context.authoritativeReply("alice","未保存")).startsWith("已保存");
        } finally {context.close();}
    }

    @Test void auditFailureCannotUndoACommittedWriteOrItsReceipt() {
        try(var session=AgentSessionContext.open(new AgentSessionContext.Snapshot("alice","session",INPUT))) {
            open("TOP");
            doThrow(new IllegalStateException("audit offline")).when(decisions).record(anyString(),any(),anyLong(),anyInt());
            assertThat(tools.remember("COLOR","BLACK","NEGATIVE","TOP","EXCLUDE")).startsWith("SAVED：");
            assertThat(context.authoritativeReply("alice","保存失败")).startsWith("已保存");
        } finally {context.close();}
    }
}
