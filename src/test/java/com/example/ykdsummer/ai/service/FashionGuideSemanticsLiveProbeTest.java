package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.config.AiUsageProperties;
import com.example.ykdsummer.ai.model.ConversationMessage;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** Uses the configured real model, but never executes business callbacks or creates image tasks. */
@EnabledIfEnvironmentVariable(named = "FASHION_GUIDE_LIVE_TEST", matches = "true")
class FashionGuideSemanticsLiveProbeTest {
    private OpenAiChatModel model() throws Exception {
        var settings = new Properties();
        try (var reader = Files.newBufferedReader(Path.of("src/main/resources/application-local.properties"), StandardCharsets.UTF_8)) {
            settings.load(reader);
        }
        var api = OpenAiApi.builder().baseUrl(settings.getProperty("spring.ai.openai.base-url"))
                .apiKey(settings.getProperty("spring.ai.openai.api-key"))
                .completionsPath("/chat/completions").build();
        return OpenAiChatModel.builder().openAiApi(api).defaultOptions(OpenAiChatOptions.builder()
                .model(settings.getProperty("app.ai.model", "deepseek-flash")).store(false).build()).build();
    }

    private ToolCallback callback(String name) {
        var callback = mock(ToolCallback.class);
        when(callback.getToolDefinition()).thenReturn(ToolDefinition.builder().name(name)
                .description(name).inputSchema("{\"type\":\"object\",\"properties\":{}}").build());
        return callback;
    }

    @Test
    void photoAnswersThePendingTryOnQuestionAndExplicitRefusalEndsIt() throws Exception {
        var planner = new LlmToolRoutePlanner(model(), new ObjectMapper(), Duration.ofSeconds(20));
        try {
            var history = List.of(new ConversationMessage(ConversationMessage.Role.USER, "选这套"),
                    new ConversationMessage(ConversationMessage.Role.ASSISTANT, "搭配图已完成。要不要看看穿在你身上的样子？发全身照就可以。"));
            var tools = List.of(callback("virtual_try_on_selected_outfit"), callback("inspect_image"));
            String pending = "\n[受信任的门店工作流：TRY_ON_SELECTED_OUTFIT]\n当前选中搭配板已完成，正在等待全身照；新请求优先。[/受信任的门店工作流]";
            var continued = planner.plan("用户无附言上传一张人物全身照" + pending, history, tools, 1).orElseThrow();
            assertThat(continued.selectedTools()).contains("virtual_try_on_selected_outfit").doesNotContain("inspect_image");
            assertThat(continued.generateImage()).isTrue();
            var declined = planner.plan("先不穿了，我就看这张搭配好了" + pending, history, tools, 0).orElseThrow();
            assertThat(declined.action()).isEqualTo("DECLINE_TRY_ON");
            assertThat(declined.selectedTools()).isEmpty();
            assertThat(declined.generateImage()).isFalse();
        } finally { planner.shutdown(); }
    }

    @Test
    void selectingSecondCandidateDoesNotAuthorizeAnImageTask() throws Exception {
        var planner = new LlmToolRoutePlanner(model(), new ObjectMapper(), Duration.ofSeconds(20));
        try {
            var plan = planner.plan("就第二件吧\n[内部临时候选]selectionSessionId=session-2；候选1=黑色裤子，2=灰色裤子[/内部临时候选]",
                    List.of(), List.of(callback("select_temporary_garment_candidate"),
                            callback("compose_temporary_garment_outfit_board"), callback("virtual_try_on_temporary_outfit")), 0).orElseThrow();
            assertThat(plan.selectedTools()).containsExactly("select_temporary_garment_candidate");
            assertThat(plan.generateImage()).isFalse();
        } finally { planner.shutdown(); }
    }

    @Test
    void realProviderCanExplainVerifiedSelectionWithoutTools() throws Exception {
        var composer = new FashionGuideReplyComposer(model(), new AiProperties(), AiUsageMeter.disabled(),
                new TokenBudgetPolicy(new AiUsageProperties()), Duration.ofSeconds(20));
        try {
            String original = "已选中第2件：灰色直筒裤。";
            String explained = composer.explainSelection("storefront:guest:live-guide",
                    "顾客希望简洁通勤风，上衣是白色衬衫。已选灰色直筒裤，颜色GRAY，图案SOLID。尚未生成搭配板。",
                    original, List.of("MAKE_BOARD", "BACK_TO_CANDIDATES", "MORE_OPTIONS"));
            assertThat(explained).isNotEqualTo(original).contains("灰");
            assertThat(explained).doesNotContain("资产ID", "TTL", "锚点", "<invoke");
        } finally { composer.close(); }
    }
}
