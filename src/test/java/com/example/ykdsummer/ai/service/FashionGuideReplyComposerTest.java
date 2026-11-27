package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.config.AiUsageProperties;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

class FashionGuideReplyComposerTest {
    private FashionGuideReplyComposer composer(ChatModel model, Duration timeout) {
        return new FashionGuideReplyComposer(model, new AiProperties(), AiUsageMeter.disabled(),
                new TokenBudgetPolicy(new AiUsageProperties()), timeout);
    }

    @Test
    void explanationCannotExecuteToolsAndUsesVerifiedSelectionFacts() {
        ChatModel model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenAnswer(call -> {
            Prompt prompt = call.getArgument(0);
            OpenAiChatOptions options = (OpenAiChatOptions) prompt.getOptions();
            assertThat(options.getToolCallbacks()).isEmpty();
            assertThat(options.getToolNames()).isEmpty();
            assertThat(options.getInternalToolExecutionEnabled()).isFalse();
            assertThat(options.getToolChoice()).isEqualTo("none");
            assertThat(prompt.getContents()).contains("灰色直筒裤", "后端会自动展示对应拼接图", "不要自动替顾客选款或试穿");
            return new ChatResponse(List.of(new Generation(new AssistantMessage(
                    "选好了，灰色直筒裤和白衬衫组合比较简洁。我会接着把它们拼在一起给你看。"))));
        });
        try (var scope = new ComposerScope(composer(model, Duration.ofSeconds(1)))) {
            assertThat(scope.value.explainSelection("storefront:guest:a", "上衣：白衬衫，下装：灰色直筒裤",
                    "已选中灰色直筒裤", List.of("MAKE_BOARD"))).contains("组合比较简洁");
        }
        verify(model, times(1)).call(any(Prompt.class));
    }

    @Test
    void timeoutPreservesVerifiedResultWithoutRetryingBusinessActions() {
        ChatModel model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenAnswer(call -> {
            Thread.sleep(2000);
            return new ChatResponse(List.of(new Generation(new AssistantMessage("迟到的回复"))));
        });
        try (var scope = new ComposerScope(composer(model, Duration.ofMillis(40)))) {
            assertThat(scope.value.explainSelection("storefront:guest:a", "", "已选中这件", List.of("MAKE_BOARD")))
                    .isEqualTo("已选中这件");
        }
        verify(model, times(1)).call(any(Prompt.class));
    }

    @Test
    void taskStatusesAndNonStorefrontRepliesAreNotCreativelyRewritten() {
        ChatModel model = mock(ChatModel.class);
        try (var scope = new ComposerScope(composer(model, Duration.ofSeconds(1)))) {
            assertThat(scope.value.compose("storefront:guest:a", "", "", "正在生成试穿图", List.of(),
                    List.of(ToolExecutionEvidence.taskCreated("try_on", "RUNNING", 1))))
                    .isEqualTo("正在生成试穿图");
            assertThat(scope.value.explainSelection("wechat-user", "", "已选中这件", List.of()))
                    .isEqualTo("已选中这件");
        }
        verifyNoInteractions(model);
    }

    @Test
    void toolMarkupFallsBackToTheAuthoritativeReceipt() {
        ChatModel model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(
                new AssistantMessage("<invoke name=\"virtual_try_on_selected_outfit\">{}</invoke>")))));
        try (var scope = new ComposerScope(composer(model, Duration.ofSeconds(1)))) {
            assertThat(scope.value.explainSelection("storefront:guest:a", "", "已选中这件", List.of()))
                    .isEqualTo("已选中这件");
        }
    }

    private record ComposerScope(FashionGuideReplyComposer value) implements AutoCloseable {
        public void close() { value.close(); }
    }
}
