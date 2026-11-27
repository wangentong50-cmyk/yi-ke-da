package com.example.ykdsummer.ai.memory;

import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.service.AiUsageMeter;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ConversationMemoryWiringTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Config.class);
    @Configuration(proxyBeanMethods = false)
    @Import({ConversationMemoryProperties.class, ConversationContextService.class, SpringAiContextCompactor.class,
            ConversationRecallService.class, ConversationHistoryTools.class})
    static class Config {
        @Bean ConversationMemoryStore store() { return mock(ConversationMemoryStore.class); }
        @Bean ChatModel model() { return mock(ChatModel.class); }
        @Bean AiProperties aiProperties() { return new AiProperties(); }
        @Bean AiUsageMeter usage() { return AiUsageMeter.disabled(); }
    }
    @Test void optInWiresFullMemoryWithoutCallingProviders() {
        runner.withPropertyValues("app.persistence.enabled=true", "app.ai.memory.enabled=true", "app.ai.memory.summarization-enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(ConversationContextService.class)
                            .hasSingleBean(ConversationHistoryTools.class).hasSingleBean(ContextCompactor.class);
                    verifyNoInteractions(context.getBean(ChatModel.class));
                });
    }
    @Test void defaultOffPreservesExistingApplicationSurface() {
        runner.run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(ConversationContextService.class)
                .doesNotHaveBean(ConversationHistoryTools.class).doesNotHaveBean(ContextCompactor.class));
    }
}
