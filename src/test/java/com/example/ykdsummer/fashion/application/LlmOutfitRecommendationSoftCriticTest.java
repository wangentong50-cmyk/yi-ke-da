package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.ykdsummer.ai.orchestration.AgentExecutionBudget;
import com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

class LlmOutfitRecommendationSoftCriticTest {

    @Test
    void invokesTheModelWithoutToolsAndAcceptsAnExplicitPass() {
        ChatModel model = mock(ChatModel.class);
        org.mockito.Mockito.when(model.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("""
                        {"decision":"PASS","candidateIndexes":[],"issues":[],"warnings":[]}
                        """)))));
        LlmOutfitRecommendationSoftCritic critic =
                new LlmOutfitRecommendationSoftCritic(model, new ObjectMapper());

        OutfitRecommendationCriticReview review = critic.review(new OutfitRecommendationCriticInput(
                0L, 1, true, false, List.of(), List.of("weather=晴天 28°C", "occasion=通勤")));

        assertThat(review.accepted()).isTrue();
        assertThat(review.warnings()).isEmpty();
        verify(model).call(any(Prompt.class));
    }

    @Test
    void preservesOnlyValidatedCandidateReferencesForRevision() {
        var review = LlmOutfitRecommendationSoftCritic.parse("""
                {"decision":"REVISE","candidateIndexes":[1],
                 "issues":["不符合通勤场景"],"warnings":[]}
                """, 2).orElseThrow();

        assertThat(review.accepted()).isFalse();
        assertThat(review.blockingIssues()).containsExactly("candidate[1]:不符合通勤场景");
        assertThat(review.candidateIndexes()).containsExactly(1);
    }

    @Test
    void abstainAndMalformedOrOutOfRangeResultsFailOpenToHardGate() {
        var abstain = LlmOutfitRecommendationSoftCritic.parse("""
                {"decision":"ABSTAIN","candidateIndexes":[],"issues":[],"warnings":[]}
                """, 1).orElseThrow();
        var malformed = LlmOutfitRecommendationSoftCritic.parse("not-json", 1);
        var outOfRange = LlmOutfitRecommendationSoftCritic.parse("""
                {"decision":"REVISE","candidateIndexes":[2],
                 "issues":["问题"],"warnings":[]}
                """, 2);

        assertThat(abstain.accepted()).isTrue();
        assertThat(abstain.warnings()).contains("soft_critic_abstain");
        assertThat(malformed).isEmpty();
        assertThat(outOfRange).isEmpty();
    }

    @Test
    void abstainsWithoutCallingModelWhenTheSharedBudgetIsExhausted() {
        ChatModel model = mock(ChatModel.class);
        LlmOutfitRecommendationSoftCritic critic =
                new LlmOutfitRecommendationSoftCritic(model, new ObjectMapper());
        AgentExecutionBudget budget = new AgentExecutionBudget(1, 1);
        assertThat(budget.tryReserveModelRequest()).isTrue();

        OutfitRecommendationCriticReview review;
        try (AgentExecutionBudgetHolder.Scope ignored = AgentExecutionBudgetHolder.open(budget)) {
            review = critic.review(new OutfitRecommendationCriticInput(
                    0L, 1, true, false, List.of(), List.of("occasion=通勤")));
        }

        assertThat(review.accepted()).isTrue();
        assertThat(review.warnings()).contains("soft_critic_budget_exhausted");
        verifyNoInteractions(model);
    }
}
