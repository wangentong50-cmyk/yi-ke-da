package com.example.ykdsummer.bot;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.orchestration.BoundedToolCallingManager;
import com.example.ykdsummer.ai.service.LlmGateway;
import com.example.ykdsummer.ai.service.RoutingLlmGateway;
import com.example.ykdsummer.bot.config.ILinkProperties;
import com.example.ykdsummer.bot.config.ILinkRateLimitProperties;
import com.example.ykdsummer.bot.config.FileProcessingProperties;
import com.example.ykdsummer.bot.config.VideoProcessingProperties;
import com.example.ykdsummer.bot.service.ILinkBotService;
import com.example.ykdsummer.fashion.application.FashionReferenceService;
import com.example.ykdsummer.fashion.application.FashionSemanticSearchService;
import com.openai.client.OpenAIClient;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

@SpringBootTest(properties = {
        "ilink.enabled=false",
        "app.persistence.enabled=false",
        "app.persistence.redis.enabled=false",
        "app.fashion.semantic.enabled=true",
        "app.fashion.reference.enabled=true"
}, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class ILinkApplicationContextTest {

    @Autowired
    private ILinkBotService botService;

    @Autowired
    private ILinkProperties properties;


    @Autowired
    private VideoProcessingProperties videoProperties;

    @Autowired
    private FileProcessingProperties fileProperties;

    @Autowired
    private ILinkRateLimitProperties rateLimitProperties;

    @Autowired
    private ChatModel springAiChatModel;

    @Autowired
    private ToolCallingManager toolCallingManager;

    @Autowired
    private LlmGateway llmGateway;

    @Autowired
    private AiProperties aiProperties;

    @Autowired
    private ApplicationContext applicationContext;

    @Test
    void startsWithoutContactingWeChatWhenDisabled() {
        var status = botService.status();
        assertFalse(status.enabled());
        assertFalse(status.polling());
        assertEquals("DISABLED", status.connectionStatus());
    }

    @Test
    void persistenceDependentFashionFeaturesStayDisabledWithoutPersistence() {
        assertFalse(applicationContext.containsBeanDefinition("fashionReferenceService"));
        assertFalse(applicationContext.containsBeanDefinition("fashionSemanticSearchService"));
        assertEquals(0, applicationContext.getBeansOfType(FashionReferenceService.class).size());
        assertEquals(0, applicationContext.getBeansOfType(FashionSemanticSearchService.class).size());
    }

    @Test
    void readsChineseFixedReplyAsUtf8() {
        assertEquals("你好，我已经收到你的文本消息。", properties.getFixedReply());
    }

    @Test
    void bindsSafeVideoDefaults() {
        assertEquals(20, videoProperties.getMaxVideoSize().toMegabytes());
        assertEquals(60, videoProperties.getMaxDuration().toSeconds());
        assertEquals(10, videoProperties.getMaxFrames());
        assertEquals(5, videoProperties.getQueueCapacity());
    }

    @Test
    void bindsSafeFileOutputDefault() {
        assertEquals(20 * 1024 * 1024, fileProperties.getMaxOutputBytes());
    }

    @Test
    void loadsSpringAiAndBoundedQueueDefaults() {
        assertEquals("OpenAiChatModel", springAiChatModel.getClass().getSimpleName());
        assertEquals(RoutingLlmGateway.class, llmGateway.getClass());
        assertEquals(600, aiProperties.getMaxCompletionTokens());
        assertEquals(4, aiProperties.getMaxAgentRounds());
        // 运行环境可以通过 AI_SYSTEM_PROMPT 覆盖默认提示词，因此不能假设值与源码常量完全相同。
        assertFalse(aiProperties.getSystemPrompt().isBlank());
        assertEquals(100, properties.getTextQueueCapacity());
        assertEquals(10, properties.getImageQueueCapacity());
        assertEquals(20, rateLimitProperties.limitFor("text"));
        assertEquals(2, rateLimitProperties.limitFor("video"));
    }

    @Test
    void usesTheFourRoundAgentToolCallingGuard() {
        assertEquals(BoundedToolCallingManager.class, toolCallingManager.getClass());
        assertEquals(4, aiProperties.getMaxAgentRounds());
    }
}
