package com.example.ykdsummer.fashion.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionCoreService;
import com.example.ykdsummer.fashion.application.FashionSearchContext;
import com.example.ykdsummer.fashion.application.FashionSearchContextStore;
import com.example.ykdsummer.fashion.application.FashionSearchFeedbackRecorder;
import com.example.ykdsummer.fashion.domain.FashionPreferenceUpdate;
import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

class FashionFeedbackToolsCallbackTest {

    @Test
    void recordsFeedbackAgainstTheLatestQueryAndPersistsOnlyExplicitPreference() {
        ToolArtifactCollector collector = new ToolArtifactCollector();
        FashionSearchContextStore contexts = new FashionSearchContextStore();
        FashionSearchFeedbackRecorder recorder = new FashionSearchFeedbackRecorder();
        FashionCoreService fashion = mock(FashionCoreService.class);
        collector.begin("feedback-user");
        contexts.remember("feedback-user", new FashionSearchContext(
                FashionSearchScope.EXTERNAL_CANDIDATE, "黑色裤子", "黑色裤子", "PANTS", "BLACK",
                List.of(), "RELAXED", "", List.of("SUMMER"), List.of("DAILY"), "", 6));
        FashionFeedbackTools tools = new FashionFeedbackTools(collector, contexts, recorder, fashion,
                AiTraceLogger.disabled());
        var memory=mock(com.example.ykdsummer.ai.memory.ConversationHistoryTools.class);
        tools.setVerifiedMemory(memory);
        org.mockito.Mockito.when(memory.remember("MATERIAL","DENIM","NEGATIVE","PANTS")).thenReturn("SAVED: confirmed");

        String result = callback(tools).call("""
                {"outcome":"UNSATISFIED","correction":"不要牛仔；我长期不喜欢牛仔",
                 "preferenceDimension":"MATERIAL","preferenceValue":"DENIM","preferencePolarity":"NEGATIVE","preferenceCategory":"PANTS"}
                """);

        assertThat(result).contains("已记录", "保存");
        assertThat(recorder.latest("feedback-user")).isPresent()
                .get().extracting("outcome").isEqualTo("UNSATISFIED");
        verify(memory).remember("MATERIAL","DENIM","NEGATIVE","PANTS");
        org.mockito.Mockito.verifyNoInteractions(fashion);
        collector.finish();
    }

    @Test
    void doesNotInventAFeedbackEventWithoutARecentQuery() {
        ToolArtifactCollector collector = new ToolArtifactCollector();
        FashionSearchContextStore contexts = new FashionSearchContextStore();
        FashionSearchFeedbackRecorder recorder = new FashionSearchFeedbackRecorder();
        FashionFeedbackTools tools = new FashionFeedbackTools(collector, contexts, recorder,
                mock(FashionCoreService.class), AiTraceLogger.disabled());
        collector.begin("feedback-user-without-query");

        assertThat(callback(tools).call("{\"outcome\":\"SATISFIED\"}"))
                .contains("没有可关联的最近一次");
        assertThat(recorder.latest("feedback-user-without-query")).isEmpty();
        collector.finish();
    }

    private static ToolCallback callback(FashionFeedbackTools tools) {
        return java.util.Arrays.stream(ToolCallbacks.from(tools))
                .filter(value -> value.getToolDefinition().name().equals("record_fashion_search_feedback"))
                .findFirst().orElseThrow();
    }
}
